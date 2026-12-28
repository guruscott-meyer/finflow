# Helpers for testing FinFlow from PowerShell.
# Load them in your window with:   . .\scripts\lib.ps1        (note the leading dot and space)
# If scripts are blocked, run this first:  Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass

# Default ports. scripts\k8s-forward.ps1 writes the ports it actually uses to .k8s-forward.ports
# (it picks a free port when another program holds the default one).
$ports = @{
    keycloak = 8080; "account-service" = 8081; "transfer-service" = 8082
    "ledger-service" = 8083; "fraud-detection-service" = 8084; "notification-service" = 8085; jaeger = 16686
}
$portFile = Join-Path $PSScriptRoot ".k8s-forward.ports"
if (Test-Path $portFile) {
    foreach ($line in Get-Content $portFile) {
        if ($line -match "^([\w-]+)=(\d+)$" -and $ports.ContainsKey($Matches[1])) { $ports[$Matches[1]] = [int]$Matches[2] }
    }
}
$KC       = "http://localhost:" + $ports.keycloak + "/realms/finflow/protocol/openid-connect/token"
$ACCOUNT  = "http://localhost:" + $ports."account-service"
$TRANSFER = "http://localhost:" + $ports."transfer-service"
$LEDGER   = "http://localhost:" + $ports."ledger-service"
$FRAUD    = "http://localhost:" + $ports."fraud-detection-service"
$NOTIFY   = "http://localhost:" + $ports."notification-service"
$JAEGER   = "http://localhost:" + $ports.jaeger

# Tokens last 5 minutes. Call these again when you get 401s.
function Get-Token([string]$User, [string]$Password) {
    (Invoke-RestMethod -Method Post -Uri $KC -Body @{
        grant_type = "password"; client_id = "finflow-dev-client"; username = $User; password = $Password
    }).access_token
}

function Get-ServiceToken {
    (Invoke-RestMethod -Method Post -Uri $KC -Body @{
        grant_type = "client_credentials"; client_id = "finflow-service"; client_secret = "dev-secret-change-me"
    }).access_token
}

# Calls an API and never throws on HTTP errors. Returns an object with Status (0 = could not connect)
# and Body (parsed JSON; always an array when the response is a JSON list).
function Invoke-Api([string]$Method, [string]$Uri, [string]$Token = "", $Body = $null, $Headers = @{}) {
    $h = @{}
    foreach ($key in $Headers.Keys) { $h[$key] = $Headers[$key] }
    if ($Token) { $h["Authorization"] = "Bearer $Token" }
    $params = @{ Method = $Method; Uri = $Uri; Headers = $h; UseBasicParsing = $true; ErrorAction = "Stop" }
    if ($null -ne $Body) {
        $params["Body"] = ($Body | ConvertTo-Json -Compress)
        $params["ContentType"] = "application/json"
    }
    $status = 0
    $content = ""
    try {
        $r = Invoke-WebRequest @params
        $status = [int]$r.StatusCode
        $content = $r.Content
    } catch {
        if ($_.Exception.Response) { $status = [int]$_.Exception.Response.StatusCode }
    }
    $json = $null
    if ($content) {
        try {
            $parsed = $content | ConvertFrom-Json
            if ($content.TrimStart().StartsWith("[")) {
                $json = @($parsed | Where-Object { $null -ne $_ })
            } else {
                $json = $parsed
            }
        } catch { }
    }
    [pscustomobject]@{ Status = $status; Body = $json }
}

# True when two numbers are equal to 4 decimal places.
function Same($Actual, $Expected) {
    [math]::Abs([decimal]$Actual - [decimal]$Expected) -lt [decimal]0.0001
}

function New-Account([string]$Token, [string]$Name, $Balance, [string]$Currency = "INR") {
    $r = Invoke-Api POST "$ACCOUNT/accounts" $Token @{ ownerName = $Name; openingBalance = $Balance; currency = $Currency }
    if ($r.Status -ne 201) { throw "Could not open account: HTTP $($r.Status)" }
    $r.Body
}

function Get-Balance([string]$AccountId, [string]$Token) {
    $r = Invoke-Api GET "$ACCOUNT/accounts/$AccountId/balance" $Token
    if ($r.Status -ne 200) { throw "Balance lookup failed: HTTP $($r.Status)" }
    [decimal]$r.Body.balance
}

# Starts a transfer; returns the full response (Status 202 for a new transfer, 200 for an idempotent retry).
function Send-Transfer([string]$Token, [string]$From, [string]$To, $Amount, [string]$Key, [string]$Currency = "INR") {
    Invoke-Api POST "$TRANSFER/transfers" $Token @{ fromAccountId = $From; toAccountId = $To; amount = $Amount; currency = $Currency } @{ "Idempotency-Key" = $Key }
}

# Polls a transfer until its status is one of $Targets (or the timeout passes). Returns the transfer.
function Wait-Status([string]$TransferId, [string]$Token, [string[]]$Targets, [int]$TimeoutSec = 20) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    do {
        $r = Invoke-Api GET "$TRANSFER/transfers/$TransferId" $Token
        if ($r.Body -and ($Targets -contains $r.Body.status)) { return $r.Body }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    $r.Body
}

# Polls a URL until it returns the expected HTTP status (or the timeout passes).
function Wait-Http([string]$Uri, [string]$Token, [int]$Expected = 200, [int]$TimeoutSec = 15) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    do {
        $r = Invoke-Api GET $Uri $Token
        if ($r.Status -eq $Expected) { return $r }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    $r
}

# Polls the ledger until a transfer has at least $Count journals.
function Wait-Journals([string]$TransferId, [int]$Count, [int]$TimeoutSec = 15) {
    $token = Get-Token "ops1" "ops123"
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    do {
        $r = Invoke-Api GET "$LEDGER/ledger/transfers/$TransferId" $token
        if ($r.Status -eq 200 -and $r.Body.Count -ge $Count) { return $r }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    $r
}

# Polls a customer's notifications until one of the given type exists for the transfer. Returns it, or $null.
function Wait-Notification([string]$Token, [string]$Type, [string]$TransferId, [int]$TimeoutSec = 15) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    do {
        $r = Invoke-Api GET "$NOTIFY/notifications" $Token
        $hit = @($r.Body | Where-Object { $_.transferId -eq $TransferId -and $_.type -eq $Type })
        if ($hit.Count -ge 1) { return $hit[0] }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    $null
}

# Polls the ops alerts until one of the given type exists for the transfer. Returns it, or $null.
function Wait-Alert([string]$Type, [string]$TransferId, [int]$TimeoutSec = 15) {
    $token = Get-Token "ops1" "ops123"
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    do {
        $r = Invoke-Api GET "$NOTIFY/notifications/alerts" $token
        $hit = @($r.Body | Where-Object { $_.transferId -eq $TransferId -and $_.type -eq $Type })
        if ($hit.Count -ge 1) { return $hit[0] }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    $null
}

# Looks up the Jaeger trace(s) that contain a transfer. Spans reach Jaeger in batches, so this waits until
# the trace covers all five services (or the timeout passes).
# Returns TraceCount, Services (the services seen) and Missing (the ones that did not show up).
function Get-Trace([string]$TransferId, [int]$TimeoutSec = 45) {
    $wanted = @("account-service", "transfer-service", "ledger-service", "fraud-detection-service", "notification-service")
    $tags = [uri]::EscapeDataString('{"transfer.id":"' + $TransferId + '"}')
    $uri = "$JAEGER/api/traces?service=transfer-service&tags=$tags&limit=20"
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    do {
        $r = Invoke-Api GET $uri
        $traces = @()
        if ($r.Status -eq 200 -and $r.Body -and $r.Body.data) { $traces = @($r.Body.data) }
        $services = @()
        foreach ($t in $traces) {
            foreach ($p in $t.processes.PSObject.Properties) { $services += $p.Value.serviceName }
        }
        $services = @($services | Sort-Object -Unique)
        $missing = @($wanted | Where-Object { $services -notcontains $_ })
        if ($traces.Count -ge 1 -and $missing.Count -eq 0) { break }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $deadline)
    [pscustomobject]@{ TraceCount = $traces.Count; Services = $services; Missing = $missing }
}

# Changes a fraud rule, e.g.  Set-Rule AMOUNT_THRESHOLD @{ amountThreshold = 200 }
function Set-Rule([string]$Code, $Fields) {
    $r = Invoke-Api PUT "$FRAUD/fraud/rules/$Code" (Get-Token "ops1" "ops123") $Fields
    if ($r.Status -ne 200) { throw "Could not update rule ${Code}: HTTP $($r.Status)" }
    $r.Body
}
