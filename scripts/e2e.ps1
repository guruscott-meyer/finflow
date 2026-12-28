# End-to-end checks for FinFlow.
# Needs: docker compose infra up, and all five services running (account, transfer, ledger, fraud, notification).
# Run from the finflow folder:
#   powershell -ExecutionPolicy Bypass -File scripts\e2e.ps1
# It waits (up to 3 minutes) for the services to be ready, so it can be run straight after startup.
# It takes about 1-2 minutes, prints PASS/FAIL per check, and puts the fraud rules back afterwards.

param(
    # How long to wait for the services and Keycloak to come up before giving up. Right after
    # "docker compose up -d" they are still starting, so the first checks would otherwise fail.
    [int]$WaitSeconds = 180
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "lib.ps1")

$run = [guid]::NewGuid().ToString("N").Substring(0, 8)
$script:passed = 0
$script:failed = 0

function Check([string]$Name, [bool]$Condition, [string]$Detail = "") {
    if ($Condition) {
        Write-Host ("  PASS  " + $Name) -ForegroundColor Green
        $script:passed++
    } else {
        Write-Host ("  FAIL  " + $Name + "  " + $Detail) -ForegroundColor Red
        $script:failed++
    }
}

function Section([string]$Title) {
    Write-Host ""
    Write-Host ("== " + $Title) -ForegroundColor Cyan
}

# ---------------------------------------------------------------------------------------------
Section "0. Preflight"

$services = @(@("account", $ACCOUNT), @("transfer", $TRANSFER), @("ledger", $LEDGER), @("fraud", $FRAUD), @("notification", $NOTIFY))
$deadline = (Get-Date).AddSeconds($WaitSeconds)
foreach ($svc in $services) {
    $waited = $false
    do {
        $r = Invoke-Api GET ($svc[1] + "/actuator/health")
        if ($r.Status -eq 200) { break }
        if (-not $waited) {
            Write-Host ("  ...waiting for " + $svc[0] + "-service (up to " + $WaitSeconds + "s in total)") -ForegroundColor DarkGray
            $waited = $true
        }
        Start-Sleep -Seconds 3
    } while ((Get-Date) -lt $deadline)
    Check ($svc[0] + "-service is up") ($r.Status -eq 200) ("(HTTP " + $r.Status + " - is it running?)")
}

# Keycloak takes the longest to start. Wait until it has loaded the finflow realm.
$realmUrl = $KC -replace "/protocol/openid-connect/token$", "/.well-known/openid-configuration"
$waited = $false
do {
    $r = Invoke-Api GET $realmUrl
    if ($r.Status -eq 200) { break }
    if (-not $waited) {
        Write-Host "  ...waiting for Keycloak and the finflow realm" -ForegroundColor DarkGray
        $waited = $true
    }
    Start-Sleep -Seconds 3
} while ((Get-Date) -lt $deadline)
Check "Keycloak has loaded the finflow realm" ($r.Status -eq 200) ("(HTTP " + $r.Status + ")")
try {
    $alice = Get-Token "alice" "alice123"
    $bob = Get-Token "bob" "bob123"
    $ops = Get-Token "ops1" "ops123"
    $svcToken = Get-ServiceToken
    Check "Keycloak issues tokens for alice, bob, ops1 and the service client" $true
} catch {
    Check "Keycloak issues tokens" $false $_.Exception.Message
}
if ($script:failed -gt 0) {
    Write-Host ""
    Write-Host "Preflight failed. Start the missing pieces and run again." -ForegroundColor Yellow
    exit 1
}

# Make the run predictable: normal threshold, velocity rule effectively off until we test it.
$rulesBefore = (Invoke-Api GET "$FRAUD/fraud/rules" $ops).Body
$null = Set-Rule "AMOUNT_THRESHOLD" @{ enabled = $true; amountThreshold = 50000 }
$null = Set-Rule "VELOCITY" @{ enabled = $true; maxTransfers = 1000; windowSeconds = 60 }

try {
    # -----------------------------------------------------------------------------------------
    Section "1. Security"

    $urls = @("$ACCOUNT/accounts", "$TRANSFER/transfers/$([guid]::NewGuid())",
              "$LEDGER/ledger/integrity", "$FRAUD/fraud/rules", "$NOTIFY/notifications")
    foreach ($url in $urls) {
        Check ("no token -> 401: " + $url) ((Invoke-Api GET $url).Status -eq 401)
    }
    Check "customer cannot read the ledger (403)" ((Invoke-Api GET "$LEDGER/ledger/integrity" $alice).Status -eq 403)
    Check "customer cannot read fraud rules (403)" ((Invoke-Api GET "$FRAUD/fraud/rules" $alice).Status -eq 403)
    $opsStart = Send-Transfer $ops ([guid]::NewGuid().ToString()) ([guid]::NewGuid().ToString()) 10 "e2e-$run-ops"
    Check "ops cannot start transfers (403)" ($opsStart.Status -eq 403)
    $internal = Invoke-Api POST "$ACCOUNT/internal/accounts/$([guid]::NewGuid())/debit" $alice `
        @{ operationId = [guid]::NewGuid().ToString(); amount = 1 }
    Check "customer cannot call internal endpoints (403)" ($internal.Status -eq 403)

    # -----------------------------------------------------------------------------------------
    Section "2. Accounts"

    $aliceAcct = New-Account $alice "Alice" 1000
    $bobAcct = New-Account $bob "Bob" 0
    $aliceId = $aliceAcct.id
    $bobId = $bobAcct.id
    Check "alice opens an account with 1000" (Same (Get-Balance $aliceId $alice) 1000)
    Check "bob opens an account with 0" (Same (Get-Balance $bobId $bob) 0)
    Check "bob cannot see alice's account (404)" ((Invoke-Api GET "$ACCOUNT/accounts/$aliceId" $bob).Status -eq 404)
    Check "ops can see alice's account (200)" ((Invoke-Api GET "$ACCOUNT/accounts/$aliceId" $ops).Status -eq 200)
    $list = Invoke-Api GET "$ACCOUNT/accounts" $alice
    Check "alice's account list contains her account" (@($list.Body | Where-Object { $_.id -eq $aliceId }).Count -eq 1)
    $badCurrency = Invoke-Api POST "$ACCOUNT/accounts" $alice @{ ownerName = "X"; openingBalance = 10; currency = "inr" }
    Check "lowercase currency is rejected (400)" ($badCurrency.Status -eq 400)
    $negative = Invoke-Api POST "$ACCOUNT/accounts" $alice @{ ownerName = "X"; openingBalance = -5; currency = "INR" }
    Check "negative opening balance is rejected (400)" ($negative.Status -eq 400)

    $scratch = New-Account $alice "Scratch" 100
    $op = [guid]::NewGuid().ToString()
    $d1 = Invoke-Api POST "$ACCOUNT/internal/accounts/$($scratch.id)/debit" $svcToken @{ operationId = $op; amount = 10; reference = "e2e" }
    $d2 = Invoke-Api POST "$ACCOUNT/internal/accounts/$($scratch.id)/debit" $svcToken @{ operationId = $op; amount = 10; reference = "e2e" }
    Check "internal debit applies" (($d1.Status -eq 200) -and ($d1.Body.replayed -eq $false))
    Check "same operationId is replayed, not applied twice" (($d2.Status -eq 200) -and ($d2.Body.replayed -eq $true))
    Check "scratch balance is 90 (debited once)" (Same (Get-Balance $scratch.id $alice) 90)
    $over = Invoke-Api POST "$ACCOUNT/internal/accounts/$($scratch.id)/debit" $svcToken `
        @{ operationId = [guid]::NewGuid().ToString(); amount = 1000 }
    Check "overdraft is refused (422)" ($over.Status -eq 422)
    $mv = Invoke-Api GET "$ACCOUNT/accounts/$($scratch.id)/movements" $alice
    Check "balance can be rebuilt from movements" (Same $mv.Body.reconstructedBalance $mv.Body.balance)

    # -----------------------------------------------------------------------------------------
    Section "3. Transfers (AC-1, AC-2, AC-3)"

    $t1 = Send-Transfer $alice $aliceId $bobId 250 "e2e-$run-1"
    Check "transfer is accepted as PENDING (202)" (($t1.Status -eq 202) -and ($t1.Body.status -eq "PENDING"))
    $s1 = Wait-Status $t1.Body.id $alice @("COMPLETED", "FAILED", "REVERSED")
    Check "AC-1: happy path ends COMPLETED" ($s1.status -eq "COMPLETED") ("(status: " + $s1.status + ")")
    Check "alice has 750" (Same (Get-Balance $aliceId $alice) 750)
    Check "bob has 250" (Same (Get-Balance $bobId $bob) 250)

    $j1 = Wait-Http "$LEDGER/ledger/transfers/$($t1.Body.id)" $ops
    Check "ledger recorded the transfer" ($j1.Status -eq 200)
    Check "ledger journal has 2 entries that sum to zero" (($j1.Body[0].entries.Count -eq 2) -and (Same $j1.Body[0].sum 0))

    Start-Sleep -Seconds 3
    $still = Invoke-Api GET "$TRANSFER/transfers/$($t1.Body.id)" $alice
    Check "a transfer below the fraud threshold is left alone" ($still.Body.status -eq "COMPLETED")

    $t1b = Send-Transfer $alice $aliceId $bobId 250 "e2e-$run-1"
    Check "retry with the same Idempotency-Key returns the same transfer (200)" `
        (($t1b.Status -eq 200) -and ($t1b.Body.id -eq $t1.Body.id))
    $conflict = Send-Transfer $alice $aliceId $bobId 999 "e2e-$run-1"
    Check "same key with a different request is a conflict (409)" ($conflict.Status -eq 409)
    $noKey = Invoke-Api POST "$TRANSFER/transfers" $alice @{ fromAccountId = $aliceId; toAccountId = $bobId; amount = 1; currency = "INR" }
    Check "missing Idempotency-Key is rejected (400)" ($noKey.Status -eq 400)
    $same = Send-Transfer $alice $aliceId $aliceId 1 "e2e-$run-same"
    Check "same account on both sides is rejected (400)" ($same.Status -eq 400)
    Check "balances unchanged after the retries" ((Same (Get-Balance $aliceId $alice) 750) -and (Same (Get-Balance $bobId $bob) 250))

    $t3 = Send-Transfer $alice $aliceId $bobId 5000 "e2e-$run-3"
    $s3 = Wait-Status $t3.Body.id $alice @("COMPLETED", "FAILED", "REVERSED")
    Check "AC-3: insufficient funds ends FAILED" (($s3.status -eq "FAILED") -and ($s3.failureReason -eq "INSUFFICIENT_FUNDS")) `
        ("(status: " + $s3.status + ", reason: " + $s3.failureReason + ")")
    Check "AC-3: no money moved" (Same (Get-Balance $aliceId $alice) 750)
    Check "AC-3: nothing in the ledger" ((Invoke-Api GET "$LEDGER/ledger/transfers/$($t3.Body.id)" $ops).Status -eq 404)

    $t2 = Send-Transfer $alice $aliceId ([guid]::NewGuid().ToString()) 100 "e2e-$run-2"
    $s2 = Wait-Status $t2.Body.id $alice @("COMPLETED", "FAILED", "REVERSED")
    Check "AC-2: unreachable receiver ends FAILED" (($s2.status -eq "FAILED") -and ($s2.failureReason -eq "ACCOUNT_NOT_FOUND")) `
        ("(status: " + $s2.status + ", reason: " + $s2.failureReason + ")")
    Check "AC-2: alice's money was refunded" (Same (Get-Balance $aliceId $alice) 750)
    $aliceMovements = (Invoke-Api GET "$ACCOUNT/accounts/$aliceId/movements" $alice).Body.movements
    Check "AC-2: statement shows the refund step" (@($aliceMovements | Where-Object { $_.reference -like "*REFUND_SENDER*" }).Count -ge 1)

    $t4 = Send-Transfer $alice $aliceId $bobId 10 "e2e-$run-4" "USD"
    $s4 = Wait-Status $t4.Body.id $alice @("COMPLETED", "FAILED", "REVERSED")
    Check "wrong currency ends FAILED (CURRENCY_MISMATCH)" (($s4.status -eq "FAILED") -and ($s4.failureReason -eq "CURRENCY_MISMATCH")) `
        ("(status: " + $s4.status + ", reason: " + $s4.failureReason + ")")

    $t5 = Send-Transfer $bob $aliceId $bobId 10 "e2e-$run-5"
    $s5 = Wait-Status $t5.Body.id $bob @("COMPLETED", "FAILED", "REVERSED")
    Check "bob cannot spend alice's money (FAILED, ACCOUNT_NOT_FOUND)" (($s5.status -eq "FAILED") -and ($s5.failureReason -eq "ACCOUNT_NOT_FOUND")) `
        ("(status: " + $s5.status + ", reason: " + $s5.failureReason + ")")
    Check "alice's balance is untouched" (Same (Get-Balance $aliceId $alice) 750)

    Check "bob cannot read alice's transfer (404)" ((Invoke-Api GET "$TRANSFER/transfers/$($t1.Body.id)" $bob).Status -eq 404)
    Check "ops can read it (200)" ((Invoke-Api GET "$TRANSFER/transfers/$($t1.Body.id)" $ops).Status -eq 200)

    # -----------------------------------------------------------------------------------------
    Section "4. Ledger"

    $st = Invoke-Api GET "$LEDGER/ledger/accounts/$aliceId/statement" $ops
    Check "alice's ledger statement nets to -250" (($st.Status -eq 200) -and (Same $st.Body.netMovement -250))
    $integrity = Invoke-Api GET "$LEDGER/ledger/integrity" $ops
    Check "the books balance" (($integrity.Body.balanced -eq $true) -and (Same $integrity.Body.netSum 0))

    # -----------------------------------------------------------------------------------------
    Section "5. Fraud rules and reversal (AC-4)"

    $rules = Invoke-Api GET "$FRAUD/fraud/rules" $ops
    Check "two rules are configured" ($rules.Body.Count -eq 2)
    Check "invalid rule value is rejected (400)" ((Invoke-Api PUT "$FRAUD/fraud/rules/AMOUNT_THRESHOLD" $ops @{ amountThreshold = -5 }).Status -eq 400)
    Check "unknown rule is not found (404)" ((Invoke-Api PUT "$FRAUD/fraud/rules/NOPE" $ops @{ enabled = $false }).Status -eq 404)

    $null = Set-Rule "AMOUNT_THRESHOLD" @{ amountThreshold = 200 }
    $t6 = Send-Transfer $alice $aliceId $bobId 250 "e2e-$run-rev"
    $s6 = Wait-Status $t6.Body.id $alice @("REVERSED", "REVERSAL_FAILED", "FAILED") 40
    Check "AC-4: flagged transfer ends REVERSED" ($s6.status -eq "REVERSED") ("(status: " + $s6.status + ")")
    Check "AC-4: reason is AMOUNT_THRESHOLD" ($s6.failureReason -eq "AMOUNT_THRESHOLD")
    Check "AC-4: alice is back to 750" (Same (Get-Balance $aliceId $alice) 750)
    Check "AC-4: bob is back to 250" (Same (Get-Balance $bobId $bob) 250)
    $j6 = Wait-Journals $t6.Body.id 2
    Check "AC-4: ledger has the transfer and its reversal" (($j6.Body.Count -eq 2) -and ($j6.Body[0].journal.kind -eq "TRANSFER") -and ($j6.Body[1].journal.kind -eq "REVERSAL"))
    Check "AC-4: both journals balance" ((Same $j6.Body[0].sum 0) -and (Same $j6.Body[1].sum 0))
    $flags = Invoke-Api GET "$FRAUD/fraud/flags" $ops
    Check "AC-4: the flag is listed" (@($flags.Body | Where-Object { $_.transferId -eq $t6.Body.id }).Count -ge 1)
    $null = Set-Rule "AMOUNT_THRESHOLD" @{ amountThreshold = 50000 }

    $null = Set-Rule "VELOCITY" @{ maxTransfers = 3; windowSeconds = 60 }
    $velocityIds = @()
    for ($i = 1; $i -le 3; $i++) {
        $tv = Send-Transfer $bob $bobId $aliceId 1 "e2e-$run-vel-$i"
        $velocityIds += $tv.Body.id
        $null = Wait-Status $tv.Body.id $bob @("COMPLETED", "FAILED", "REVERSED")
    }
    $v3 = Wait-Status $velocityIds[2] $bob @("REVERSED", "REVERSAL_FAILED", "FAILED") 40
    $v1 = Wait-Status $velocityIds[0] $bob @("COMPLETED", "REVERSED")
    $v2 = Wait-Status $velocityIds[1] $bob @("COMPLETED", "REVERSED")
    Check "velocity: first two transfers stay COMPLETED" (($v1.status -eq "COMPLETED") -and ($v2.status -eq "COMPLETED"))
    Check "velocity: the third is flagged and REVERSED" (($v3.status -eq "REVERSED") -and ($v3.failureReason -eq "VELOCITY")) `
        ("(status: " + $v3.status + ", reason: " + $v3.failureReason + ")")
    Check "velocity: alice 752, bob 248" ((Same (Get-Balance $aliceId $alice) 752) -and (Same (Get-Balance $bobId $bob) 248))

    # -----------------------------------------------------------------------------------------
    Section "5b. Notifications (FR-N1, FR-N2)"

    $alice = Get-Token "alice" "alice123"
    $bob = Get-Token "bob" "bob123"
    $n1 = Wait-Notification $alice "TRANSFER_COMPLETED" $t1.Body.id
    Check "alice was told her transfer completed" ($null -ne $n1)
    Check "the message names the amount" (($null -ne $n1) -and ($n1.message -like "*250 INR*"))
    $n3 = Wait-Notification $alice "TRANSFER_FAILED" $t3.Body.id
    Check "alice was told the insufficient-funds transfer failed" (($null -ne $n3) -and ($n3.message -like "*insufficient funds*"))
    $n6 = Wait-Notification $alice "TRANSFER_REVERSED" $t6.Body.id
    Check "alice was told the flagged transfer was reversed" ($null -ne $n6)
    $alert = Wait-Alert "TRANSFER_FLAGGED" $t6.Body.id
    Check "ops received a fraud alert for the flagged transfer" ($null -ne $alert)
    Check "the sender is not told it was flagged" ($null -eq (Wait-Notification $alice "TRANSFER_FLAGGED" $t6.Body.id 2))
    Check "customers cannot read ops alerts (403)" ((Invoke-Api GET "$NOTIFY/notifications/alerts" $alice).Status -eq 403)
    $bobSees = (Invoke-Api GET "$NOTIFY/notifications" $bob).Body
    Check "bob cannot see alice's notifications" (@($bobSees | Where-Object { $_.transferId -eq $t1.Body.id }).Count -eq 0)
    if ($null -ne $n1) {
        Check "bob cannot mark alice's notification read (404)" ((Invoke-Api POST "$NOTIFY/notifications/$($n1.id)/read" $bob).Status -eq 404)
        Check "alice can mark it read (204)" ((Invoke-Api POST "$NOTIFY/notifications/$($n1.id)/read" $alice).Status -eq 204)
        $unread = (Invoke-Api GET "$NOTIFY/notifications?unread=true" $alice).Body
        Check "a read notification drops out of the unread list" (@($unread | Where-Object { $_.id -eq $n1.id }).Count -eq 0)
    }

    # -----------------------------------------------------------------------------------------
    Section "5c. Tracing (AC-6)"

    if ((Invoke-Api GET "$JAEGER/api/services").Status -ne 200) {
        Write-Host "  SKIP  Jaeger is not reachable at $JAEGER (start it from the infra folder with: docker compose up -d)" -ForegroundColor Yellow
    } else {
        $trace1 = Get-Trace $t1.Body.id
        Check "AC-6: the completed transfer has a trace in Jaeger" ($trace1.TraceCount -ge 1)
        Check "AC-6: it is ONE trace, not several" ($trace1.TraceCount -eq 1) ("(traces found: " + $trace1.TraceCount + ")")
        Check "AC-6: the trace crosses all five services" ($trace1.Missing.Count -eq 0) ("(missing: " + ($trace1.Missing -join ", ") + ")")
        $trace6 = Get-Trace $t6.Body.id
        Check "AC-6: the reversed transfer, from request to reversal, is also ONE trace" ($trace6.TraceCount -eq 1) ("(traces found: " + $trace6.TraceCount + ")")
        Check "AC-6: and it covers all five services" ($trace6.Missing.Count -eq 0) ("(missing: " + ($trace6.Missing -join ", ") + ")")
    }

    # -----------------------------------------------------------------------------------------
    Section "6. Final check"

    $final = Invoke-Api GET "$LEDGER/ledger/integrity" $ops
    Check "after everything, the books still balance" (($final.Body.balanced -eq $true) -and (Same $final.Body.netSum 0))
}
finally {
    foreach ($rule in $rulesBefore) {
        $null = Invoke-Api PUT ("$FRAUD/fraud/rules/" + $rule.code) (Get-Token "ops1" "ops123") `
            @{ enabled = $rule.enabled; amountThreshold = $rule.amountThreshold; maxTransfers = $rule.maxTransfers; windowSeconds = $rule.windowSeconds }
    }
    Write-Host ""
    Write-Host "Fraud rules restored." -ForegroundColor DarkGray
}

Write-Host ""
$summary = "Passed: " + $script:passed + "   Failed: " + $script:failed
if ($script:failed -eq 0) { Write-Host $summary -ForegroundColor Green } else { Write-Host $summary -ForegroundColor Red }
exit $script:failed
