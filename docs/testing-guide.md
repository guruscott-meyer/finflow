# FinFlow testing guide

Four layers, from fastest to most thorough:

1. **Unit and integration tests** (`mvn clean install`): no Kafka needed, real Postgres in Docker.
2. **End-to-end script** (`scripts\e2e.ps1`): the whole system with real Kafka and Keycloak, about 50 checks.
3. **Manual scenarios**: things a script can't do well (stopping services, poison messages, database rules).
4. **Troubleshooting table**: what to look at when a transfer gets stuck.

All commands are for Windows PowerShell and are run from the `finflow` folder unless stated.

---

## 1. Automated tests

```
mvn clean install
```

Needs Docker Desktop running (Testcontainers starts a throwaway Postgres). Expect `BUILD SUCCESS`.
To run one module only: `mvn -pl ledger-service test`. To run one test class: `mvn -pl transfer-service test -Dtest=TransferSagaTest`.

| Module | What its tests prove |
|--------|----------------------|
| finflow-security | Keycloak roles become Spring roles |
| account-service | Security rules (401/403), account API, owner-only access, idempotent debit/credit, no overdraft even with 20 parallel debits, append-only history, saga commands (ownership, currency, replays) |
| transfer-service | Request API, idempotency keys, every saga path (success, insufficient funds, refund, duplicate and out-of-order replies), fraud reversal and failed reversal, timeouts (the right command is retried in each status, retries back off, one escalation, finished transfers left alone, late replies still accepted) |
| ledger-service | Balanced journals, one journal per transfer, database refuses unbalanced or edited entries, reversal journals, integrity report |
| notification-service | Right message to the right person for completed, failed and reversed transfers; ops alerts for flagged transfers and failed reversals; one notification per event even if delivered twice; customers see and mark read only their own |
| fraud-detection-service | Threshold ("at or above"), velocity window, disabled rules, both rules at once, one flag per transfer, rule changes without restart |

These tests do not use Kafka. The next two layers are the ones that do.

---

## 2. Prerequisites for the end-to-end script and manual tests

1. Docker infra, from the `infra` folder:
   ```
   docker compose up -d
   docker compose ps
   ```
   Every service should show `running` (databases may show `healthy`).
2. Start the five services, each in its own PowerShell window, from `finflow`:
   ```
   mvn -pl account-service spring-boot:run
   mvn -pl transfer-service spring-boot:run
   mvn -pl ledger-service spring-boot:run
   mvn -pl fraud-detection-service spring-boot:run
   mvn -pl notification-service spring-boot:run
   ```
   Wait for `Started ...Application` in each window.
3. Quick health check in a fifth window:
   ```
   foreach ($p in 8081,8082,8083,8084,8085) { (Invoke-RestMethod "http://localhost:$p/actuator/health").status }
   ```
   You should see `UP` five times.

---

## 3. The end-to-end script

First time only (allows local scripts in this window and removes the "downloaded from the internet" block):
```
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
Unblock-File scripts\*.ps1
```

Run it:
```
.\scripts\e2e.ps1
```
(All five services must be running, or the preflight section tells you which one is missing.)

It prints `PASS` or `FAIL` per check and a summary. It takes about one to two minutes. Each run creates its own accounts and
idempotency keys, so you can run it repeatedly. It changes the fraud rules during the run and puts them back at the end.

| Section | Covers |
|---------|--------|
| 0 Preflight | All four services up, Keycloak issues tokens |
| 1 Security | No token gives 401; wrong role gives 403 (customer on ledger and fraud, ops starting a transfer, customer on internal endpoints) |
| 2 Accounts | Open, read balance, owner-only visibility, ops access, validation, internal debit idempotency, overdraft refused, balance rebuilt from movements |
| 3 Transfers | AC-1 success, AC-3 insufficient funds, AC-2 unreachable receiver with refund, retry with same key, key conflict, missing key, same account, wrong currency, spending someone else's money, who can read a transfer |
| 4 Ledger | Statement nets correctly, books balance |
| 5 Fraud | Rule list and validation, AC-4 threshold reversal (balances restored, ledger reversal journal, flag listed), velocity rule |
| 5c Tracing | Each transfer is a single Jaeger trace that spans all five services (skipped if Jaeger is not running) |
| 5b Notifications | Sender told about completed, failed and reversed transfers; ops alerted when a transfer is flagged; the sender is not told it was flagged; notifications are private; mark-as-read and the unread filter |
| 6 Final | Books still balance after everything |

**If a check fails:** the line shows the actual status. Look in the four service windows for errors around the same time, and
use the troubleshooting table in section 5.

**If the script stops with an error before the summary:** run `.\scripts\e2e.ps1` again; the fraud rules are restored by a
`finally` block, but you can confirm with `Invoke-RestMethod http://localhost:8084/fraud/rules -Headers @{Authorization="Bearer $ops"}`
(after loading the helpers, below). Defaults are `AMOUNT_THRESHOLD` 50000, `VELOCITY` 5 transfers per 60 seconds.

### Using the helpers by hand

`scripts\lib.ps1` holds the same helper functions the script uses. Load them in your window with a leading dot and a space:
```
. .\scripts\lib.ps1
$alice = Get-Token alice alice123
$bob   = Get-Token bob bob123
$ops   = Get-Token ops1 ops123
```
Useful commands: `New-Account`, `Get-Balance`, `Send-Transfer`, `Wait-Status`, `Wait-Journals`, `Set-Rule`, `Invoke-Api`.
Tokens expire after 5 minutes; call `Get-Token` again when you see 401.

---

## 4. Manual scenarios

Load the helpers and set up two accounts first:
```
. .\scripts\lib.ps1
$alice = Get-Token alice alice123
$bob   = Get-Token bob bob123
$ops   = Get-Token ops1 ops123
$a = New-Account $alice "Alice" 1000
$b = New-Account $bob "Bob" 0
```

### A. A service is down: nothing is lost, and it catches up

**A1. Account service down.**
1. Stop `account-service` (Ctrl+C in its window).
2. Send a transfer and look at it after a few seconds:
   ```
   $t = Send-Transfer $alice $a.id $b.id 10 "manual-a1"
   Start-Sleep 5
   (Invoke-Api GET "$TRANSFER/transfers/$($t.Body.id)" $alice).Body.status
   ```
   Expected: `PENDING`. The command waits safely in Kafka.
3. Start `account-service` again. Within about 20 seconds:
   ```
   Wait-Status $t.Body.id $alice @("COMPLETED") 60 | Select-Object status
   ```
   Expected: `COMPLETED`. Then check alice's balance is exactly 990 (one debit, not two) and bob's is 10.

**A2. Ledger service down.**
1. Stop `ledger-service`. Send a transfer (e.g. 10 from alice to bob) and wait for `COMPLETED`.
2. Start `ledger-service`. After a few seconds:
   ```
   Wait-Journals $t.Body.id 1 | Select-Object Status
   ```
   Expected: status 200. The ledger catches up from where it stopped, and nothing is posted twice.

**A3. Notification service down.**
1. Stop `notification-service`. Send a transfer (e.g. 10 from alice to bob) and wait for `COMPLETED`.
2. Start `notification-service`. After a few seconds:
   ```
   Wait-Notification $alice "TRANSFER_COMPLETED" $t.Body.id | Select-Object title, message
   ```
   Expected: the notification appears, once. Messages are never lost while a consumer is down, and a re-delivery never sends a second one.

You can also watch the stand-in delivery: each new notification is printed in the notification service window as a line starting with `NOTIFY`. Real email or SMS delivery would replace that.

**A4. Timeouts: retries, then an alert, then recovery.** This shows the saga repairing itself. The normal timings are slow (the first retry
after 30 seconds, an alert after about 12 minutes), so start the transfer service with short ones:
1. Stop `transfer-service` (Ctrl+C) and start it again with these settings in the same window:
   ```
   $env:FINFLOW_SAGA_TIMEOUT_SECONDS = "10"
   $env:FINFLOW_SAGA_BASE_BACKOFF_SECONDS = "5"
   $env:FINFLOW_SAGA_MAX_ATTEMPTS = "2"
   mvn -pl transfer-service spring-boot:run
   ```
2. Stop `account-service`. Send a transfer of 10 from alice to bob (using the setup above) and note its id.
3. Watch the transfer service window. After about 10 seconds you see `has been PENDING for over 10s; retrying (attempt 1)`, again
   after about 10 more seconds (attempt 2), and then, after roughly 40 seconds in total, `is stuck in PENDING after 2 retries; ops
   have been alerted`. The status stays `PENDING` throughout: the sweep never gives up on the money.
4. As ops, look for the alert (the notification service must be running):
   ```
   (Invoke-Api GET "$NOTIFY/notifications/alerts" $ops).Body | Where-Object { $_.type -eq "TRANSFER_STUCK" } | Select-Object title, message
   ```
5. Start `account-service` again. The transfer finishes within a few seconds:
   ```
   Wait-Status $t.Body.id $alice @("COMPLETED") 60 | Select-Object status
   ```
   Several copies of the debit command were queued while the service was down. Check that alice's balance dropped by exactly 10 and
   bob's rose by exactly 10: the repeats were recognised and ignored.
6. Remove the short timings from your window so they do not stay in force for later runs:
   ```
   Remove-Item Env:FINFLOW_SAGA_TIMEOUT_SECONDS, Env:FINFLOW_SAGA_BASE_BACKOFF_SECONDS, Env:FINFLOW_SAGA_MAX_ATTEMPTS
   ```
   then restart the transfer service.

### B. A reversal that cannot happen (REVERSAL_FAILED)

The receiver spends the money before fraud looks at the transfer. To make that deterministic, stop the fraud service while it happens.

1. Lower the threshold while the fraud service is still running (the drain transfers below are under 200, so they are not flagged):
   ```
   $null = Set-Rule AMOUNT_THRESHOLD @{ amountThreshold = 200 }
   ```
2. Stop `fraud-detection-service` (Ctrl+C).
3. Alice sends 250 to bob, and bob moves it all away in two small transfers:
   ```
   $c = New-Account $alice "Alice2" 0
   $t = Send-Transfer $alice $a.id $b.id 250 "manual-b-1"
   Wait-Status $t.Body.id $alice @("COMPLETED") | Select-Object status
   $d1 = Send-Transfer $bob $b.id $c.id 125 "manual-b-2"; Wait-Status $d1.Body.id $bob @("COMPLETED") | Out-Null
   $d2 = Send-Transfer $bob $b.id $c.id 125 "manual-b-3"; Wait-Status $d2.Body.id $bob @("COMPLETED") | Out-Null
   Get-Balance $b.id $bob
   ```
   Expected: bob's balance is 0.
4. Start `fraud-detection-service` again. It reads the backlog, flags the 250 transfer, and the claw-back fails:
   ```
   Wait-Status $t.Body.id $alice @("REVERSAL_FAILED","REVERSED") 60 | Select-Object status, failureReason
   ```
   Expected: `REVERSAL_FAILED` with reason `REVERSAL_INSUFFICIENT_FUNDS`. No money moves: alice stays 250 down, bob stays at 0.
   The transfer service logs nothing alarming; this state is meant to be picked up by a person.
5. Put the threshold back:
   ```
   $null = Set-Rule AMOUNT_THRESHOLD @{ amountThreshold = 50000 }
   ```

### C. A poison message goes to the dead-letter topic

Run this from the `infra` folder. It sends text that is not valid JSON to `transfer.events`:
```
"this is not json" | docker compose exec -T kafka /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 --topic transfer.events
```
The ledger and fraud services each try 4 times (about 3 seconds), then park it. After about 10 seconds:
```
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic transfer.events.DLT --from-beginning --max-messages 1 --timeout-ms 15000
```
Expected: you see `this is not json`. Then send a normal transfer from the `finflow` folder and confirm it still completes and appears in
the ledger: the bad message did not block the topic.

List all topics to see if anything else has failed (any name ending in `.DLT` means a message was parked):
```
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list
```
After the test, `transfer.events.DLT` will exist from this experiment. That is expected.

### D. The database enforces the rules by itself

Run from the `infra` folder. Each command should fail with the error shown, which proves the rule does not depend on the Java code.

| Command | Expected error |
|---------|----------------|
| `docker compose exec account-db psql -U account -d account -c "update accounts set balance = -1;"` | `balance_non_negative` |
| `docker compose exec account-db psql -U account -d account -c "delete from account_movements;"` | `account_movements is append-only` |
| `docker compose exec ledger-db psql -U ledger -d ledger -c "update ledger_entries set amount = 1;"` | `ledger_entries is append-only` |
| `docker compose exec ledger-db psql -U ledger -d ledger -c "delete from journals;"` | `journals is append-only` |
| `docker compose exec ledger-db psql -U ledger -d ledger -c "insert into journals (id, transfer_id, kind, currency) values (gen_random_uuid(), gen_random_uuid(), 'TRANSFER', 'INR');"` | `fewer than two entries` |
| `docker compose exec transfer-db psql -U transfer -d transfer -c "update transfers set status = 'BOGUS';"` | `transfers_status_check` |

And two read-only checks that should always hold:
```
docker compose exec ledger-db psql -U ledger -d ledger -c "select coalesce(sum(amount),0) as net from ledger_entries;"
docker compose exec transfer-db psql -U transfer -d transfer -c "select status, count(*) from transfers group by status;"
```
The first must show `0`. The second shows how many transfers are in each state; when nothing is running, there should be no `PENDING`, `DEBITED`, `COMPENSATING` or `REVERSING`.

### E. Nothing is left waiting in an outbox

When the system is idle (a few seconds after your last transfer), no message should be waiting to be sent:
```
docker compose exec account-db  psql -U account  -d account  -c "select count(*) from outbox where published_at is null;"
docker compose exec transfer-db psql -U transfer -d transfer -c "select count(*) from outbox where published_at is null;"
docker compose exec fraud-db    psql -U fraud    -d fraud    -c "select count(*) from outbox where published_at is null;"
```
Expected: `0` each. A number that stays above zero means that service cannot reach Kafka.

---

## 5. Troubleshooting stuck transfers

| Transfer stays in | Likely cause | Where to look |
|-------------------|--------------|---------------|
| `PENDING` | Account service not running, or the command never left the transfer service | Account service window; unpublished rows in the transfer outbox (E). The transfer is retried automatically (see scenario A4) |
| `DEBITED` | Credit to the receiver is not being answered | Account service window; `account.events` consumer errors in the transfer service window |
| `COMPLETED` when it should be `REVERSED` | Fraud service not running, rule not matched, or flag not consumed | Fraud service window; `GET /fraud/flags`; transfer service window for `fraud.events` errors |
| `REVERSING` | Account service not answering the claw-back | Account service window |
| `COMPENSATING` | Account service not answering the refund | Account service window |
| `COMPLETED` but no ledger journal | Ledger service down, or the message was parked | Ledger service window; list topics for `.DLT` (C) |
| `REVERSAL_FAILED` | The receiver already spent the money | Intended; needs a person (see B) |
| No traces in Jaeger | Jaeger not running, or spans not leaving a service | `docker compose ps` for `jaeger`; look for `Failed to export` in the service window; services started before a rebuild still run old code |
| Transfer finished but no notification | Notification service down, or the message was parked | Notification service window; list topics for `.DLT` (C) |

General checks:
- Kafka logs: `docker compose logs kafka --tail 50` (from `infra`).
- 401 everywhere: your token expired; call `Get-Token` again.
- Connection refused on a port: that service is not running.
- Messages that fail repeatedly end up in `<topic>.DLT`; list topics (C) to see whether any exist.

## 6a. Running the services in containers

Instead of five `mvn spring-boot:run` windows, Docker can run the five services too. The infrastructure (Keycloak, Kafka, the
databases) is unchanged. The services only start when you ask for the `apps` profile.

1. **Stop any services you started by hand** (Ctrl+C in each window). The containers use the same ports 8081 to 8085, so a
   leftover process would block them.
2. From the `infra` folder:
   ```
   docker compose --profile apps up -d --build
   ```
   The first build takes several minutes (it downloads the Maven libraries once; later builds are much faster).
3. Wait until the services report `healthy` (about a minute after the build):
   ```
   docker compose --profile apps ps
   ```
4. From `finflow`, run the same script as before. It does not know or care whether the services are processes or containers:
   ```
   .\scripts\e2e.ps1
   ```

Handy commands (from `infra`):

| Task | Command |
|------|---------|
| Follow one service's log | `docker compose logs -f account-service` |
| Stop one service (scenario A) | `docker compose stop account-service` |
| Start it again | `docker compose start account-service` |
| Rebuild and restart one service after a code change | `docker compose --profile apps up -d --build account-service` |
| Stop everything, keep the data | `docker compose --profile apps down` |
| Stop everything and delete all data | `docker compose --profile apps down -v` |

In scenarios A and B, "stop the service" means `docker compose stop <name>` and "start it again" means `docker compose start <name>`.
Rebuilding is not automatic: after you change code, run the rebuild command, or the container keeps running the old jar.

Running all of this needs roughly 6 to 8 GB of memory for Docker. If containers keep restarting or exit with code 137, raise
Docker Desktop's memory limit (Settings, Resources).

## 6b. Tracing: following one transfer through all five services

Jaeger starts with the rest of the infrastructure (`docker compose up -d` in `infra`). Every service sends its spans to it.
Traces are kept in memory, so they disappear when the Jaeger container restarts.

**See a transfer's trace**
1. Make a transfer and note its id, for example:
   ```
   . .\scripts\lib.ps1
   $alice = Get-Token alice alice123; $bob = Get-Token bob bob123
   $a = New-Account $alice "Alice" 1000; $b = New-Account $bob "Bob" 0
   $t = Send-Transfer $alice $a.id $b.id 250 "trace-demo-1"
   $t.Body.id
   ```
2. Open http://localhost:16686. Under **Service** pick `transfer-service`, put `transfer.id=<the id>` in **Tags**, and click **Find Traces**.
3. Open the one result. You should see a single trace with spans from all five services, in order: the HTTP request, the
   command to the account service, its reply, the completed event, then the ledger, fraud and notification services
   handling that event. The span called `outbox publish` is the hop where a message leaves a service.

**Command line version** (what `e2e.ps1` does):
```
Get-Trace $t.Body.id
```
This shows `TraceCount` (should be 1) and which services appeared.

**Correlated logs.** The trace id is the long hex number at the top of the Jaeger page. Every log line written while handling
that transfer carries it in square brackets, in the form `[traceId-spanId]`. To find all of them:
- services started with Maven: use Ctrl+F in each window, or redirect the output to a file and search it;
- services in containers (from `infra`):
  ```
  docker compose --profile apps logs account-service transfer-service ledger-service fraud-detection-service notification-service | Select-String "<traceId>"
  ```
You will see lines such as `Queued DebitAccount for transfer ...`, `Recorded transfer ... in the ledger` and `NOTIFY ...` all
carrying the same trace id.

**A trace for a reversal.** Lower the fraud threshold (`Set-Rule AMOUNT_THRESHOLD @{ amountThreshold = 200 }`), send a transfer
of 250, wait for `REVERSED`, then search its trace the same way. The whole story is one trace: the request, the completion, the
fraud flag, the claw-back and the ledger reversal. Put the threshold back to 50000 afterwards.

## 6. Starting from scratch

Stop the four services (Ctrl+C), then from `infra`:
```
docker compose down -v
docker compose up -d
```
`-v` deletes the database volumes and Kafka data, so every account, transfer and ledger entry is gone, and Keycloak re-imports its realm.
Start the services again afterwards. Don't run this when you want to keep data.
