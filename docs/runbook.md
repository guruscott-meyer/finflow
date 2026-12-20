# FinFlow runbook: build, run, demonstrate

All commands are for Windows PowerShell. "From `finflow`" means the folder that contains the parent `pom.xml`;
"from `infra`" means `finflow\infra`.

What "deploy" means here: the system runs locally with Docker. The Kubernetes (Helm), CI/CD and AWS (Terraform) parts of the BRD
are not built yet, so there is nothing to deploy to a cloud.

## 0. What you need

| Need | Check |
|------|-------|
| Docker Desktop, running, with about 8 GB of memory available to it | `docker version` shows a Client and a Server |
| JDK 21 | `java -version` |
| Maven 3.9 | `mvn -v` (should also report Java 21) |
| About 20 GB of free disk | `[math]::Round((Get-PSDrive C).Free / 1GB, 1)` |

## 1. Build

1. Open PowerShell in `finflow`.
2. Make sure Docker is running (`docker ps` must answer). The tests start throwaway databases in Docker.
3. If the whole stack is running from an earlier session, stop it first so the build has memory:
   `cd infra; docker compose --profile apps down; cd ..`
4. Build and test everything:
   ```
   mvn clean install
   ```
   About 5 to 10 minutes. Expect `BUILD SUCCESS` and eight modules in the summary (the parent, `finflow-security`,
   `finflow-events` and the five services).

## 2. Deploy locally (choose A, B or C)

All give the same system on the same ports. A uses the least memory and is easiest to debug. B proves the Docker images work. C runs it the way production will.

| Service | Port |
|---------|------|
| account-service | 8081 |
| transfer-service | 8082 |
| ledger-service | 8083 |
| fraud-detection-service | 8084 |
| notification-service | 8085 |
| Keycloak (login), admin / admin | 8080 |
| Jaeger (trace viewer) | 16686 |

### A. Infrastructure in Docker, services from Maven

1. Start the infrastructure, from `infra`:
   ```
   docker compose up -d
   docker compose ps
   ```
   This starts Keycloak, Kafka, Jaeger and five Postgres databases. Wait about a minute until the databases show `healthy`.
2. Open five PowerShell windows, each in `finflow`, and run one command in each:
   ```
   mvn -pl account-service spring-boot:run
   mvn -pl transfer-service spring-boot:run
   mvn -pl ledger-service spring-boot:run
   mvn -pl fraud-detection-service spring-boot:run
   mvn -pl notification-service spring-boot:run
   ```
   Wait for `Started ...Application` in each. Leave the windows open.
3. Check them, from any window:
   ```
   foreach ($p in 8081,8082,8083,8084,8085) { (Invoke-RestMethod "http://localhost:$p/actuator/health").status }
   ```
   Five lines of `UP`.

### B. Everything in containers

1. Stop any services you started by hand (Ctrl+C in each window): the containers use the same ports.
2. From `infra`, build the five images one at a time (building them together can exhaust Docker's memory):
   ```
   docker compose --profile apps build account-service
   docker compose --profile apps build transfer-service
   docker compose --profile apps build ledger-service
   docker compose --profile apps build fraud-detection-service
   docker compose --profile apps build notification-service
   ```
3. Start everything and wait for `healthy`:
   ```
   docker compose --profile apps up -d
   docker compose --profile apps ps
   ```
   About two minutes on a fast machine. Run the health loop from A3 to confirm.

   On a slower machine, start in stages so everything does not compete for the CPU at once: first `docker compose up -d` (only
   the infrastructure) and wait until `docker compose ps` shows it healthy; then start the services in two batches, for example
   `docker compose --profile apps up -d account-service transfer-service`, wait for `healthy`, then the other three.
   Each service is limited to 640 MB, so five of them cannot exhaust Docker's memory.

### C. On Kubernetes

The same system on a local Kubernetes cluster, packaged with Helm. It needs Docker Desktop's Kubernetes enabled, Helm installed
and about 10 GB of memory for Docker. The full steps are in `kubernetes.md`; in short:

1. Stop the compose stack and any services run from Maven.
2. Build the five images (the commands in B2).
3. `.\scripts\k8s-up.ps1`
4. `.\scripts\k8s-forward.ps1`, then continue at "Verify the system": every command works unchanged.
5. To remove it: `.\scripts\k8s-down.ps1` (add `-DeleteData` to wipe the data).

## 3. Verify the system

From `finflow`:
```
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
Unblock-File scripts\*.ps1
.\scripts\e2e.ps1
```
About two minutes. Every line should say `PASS`, ending with `Failed: 0`. Run it once before a demo: it also warms the services up.

## 4. Demonstrate

Logins: alice / alice123 and bob / bob123 are customers, ops1 / ops123 is operations. Tokens last 5 minutes; if a command
returns 401, run the three `Get-Token` lines again.

### Setup (once)

```
. .\scripts\lib.ps1
$alice = Get-Token alice alice123
$bob = Get-Token bob bob123
$ops = Get-Token ops1 ops123
$a = New-Account $alice "Alice" 1000
$b = New-Account $bob "Bob" 0
```
(The first line has a dot and a space before the path. They load the helper functions.)

### Demo 1: Access is controlled

```
(Invoke-Api GET "$ACCOUNT/accounts").Status                 # no token: 401
(Invoke-Api GET "$ACCOUNT/accounts" $alice).Status          # alice's token: 200
(Invoke-Api GET "$ACCOUNT/accounts/$($a.id)" $bob).Status   # bob asks for alice's account: 404
```
Say: every request needs a valid Keycloak token, and customers only see their own accounts.

### Demo 2: A transfer end to end (AC-1)

```
$t = Send-Transfer $alice $a.id $b.id 250 "demo-1"
$t.Body.status                                              # PENDING: accepted, processing in the background
Wait-Status $t.Body.id $alice @("COMPLETED") | Select-Object status
Get-Balance $a.id $alice                                    # 750
Get-Balance $b.id $bob                                      # 250
(Wait-Journals $t.Body.id 1).Body | ConvertTo-Json -Depth 5
Wait-Notification $alice "TRANSFER_COMPLETED" $t.Body.id | Select-Object title, message
```
Say: five services cooperated over Kafka. The ledger recorded two entries (minus 250 and plus 250) that sum to zero, and the
customer was notified.

### Demo 3: A transfer that is refused (AC-3)

```
$t3 = Send-Transfer $alice $a.id $b.id 5000 "demo-3"
Wait-Status $t3.Body.id $alice @("FAILED") | Select-Object status, failureReason    # INSUFFICIENT_FUNDS
Get-Balance $a.id $alice                                                             # still 750
```

### Demo 4: Money is taken, then safely returned (AC-2)

```
$t4 = Send-Transfer $alice $a.id ([guid]::NewGuid().ToString()) 100 "demo-4"
Wait-Status $t4.Body.id $alice @("FAILED") | Select-Object status, failureReason    # ACCOUNT_NOT_FOUND
Get-Balance $a.id $alice                                                             # 750 again
(Invoke-Api GET "$ACCOUNT/accounts/$($a.id)/movements" $alice).Body.movements | Select-Object type, amount, reference
```
Say: the receiver does not exist, so the saga refunded the sender. The statement shows the debit and the refund, and each
reference names the step.

### Demo 5: Retrying is safe

```
$again = Send-Transfer $alice $a.id $b.id 250 "demo-1"
$again.Status                                               # 200, not 202
$again.Body.id -eq $t.Body.id                               # True: the same transfer
Get-Balance $a.id $alice                                    # unchanged
```
Say: the client sent the same Idempotency-Key, so a retry after a timeout cannot move money twice.

### Demo 6: Fraud detection reverses a transfer (AC-4)

```
Set-Rule AMOUNT_THRESHOLD @{ amountThreshold = 200 }       # rules change without restarting anything
$t6 = Send-Transfer $alice $a.id $b.id 250 "demo-6"
Wait-Status $t6.Body.id $alice @("REVERSED") 40 | Select-Object status, failureReason
Get-Balance $a.id $alice; Get-Balance $b.id $bob            # back to 750 and 250
(Wait-Journals $t6.Body.id 2).Body.journal | Select-Object kind     # TRANSFER, REVERSAL
Wait-Alert "TRANSFER_FLAGGED" $t6.Body.id | Select-Object title, message
Wait-Notification $alice "TRANSFER_REVERSED" $t6.Body.id | Select-Object title
Set-Rule AMOUNT_THRESHOLD @{ amountThreshold = 50000 }     # put it back
```
Say: the transfer completed, fraud flagged it, and the money was clawed back automatically. The ledger did not edit history,
it added an opposite entry. Ops got an alert, the customer was told, and the sender was not told it was flagged.

### Demo 7: One transfer, one trace (AC-6)

1. Open http://localhost:16686.
2. Service: `transfer-service`. Tags: `transfer.id=<the id from Demo 6>` (print it with `$t6.Body.id`). Click Find Traces.
3. Open the result. One trace, spans from all five services, in order.
4. To show the logs: copy the trace id from the page and search the service windows (or, for containers, run
   `docker compose --profile apps logs | Select-String "<trace id>"` from `infra`). Every line for that transfer carries it.

### Demo 8: A service fails and nothing is lost

Stop the account service: press Ctrl+C in its window (option A), or run `docker compose stop account-service` from `infra` (option B). Then:
```
$alice = Get-Token alice alice123
$t8 = Send-Transfer $alice $a.id $b.id 10 "demo-8"
Start-Sleep 5
(Invoke-Api GET "$TRANSFER/transfers/$($t8.Body.id)" $alice).Body.status    # PENDING: waiting, not lost
```
Start the account service again (the same Maven command, or `docker compose start account-service`), then:
```
Wait-Status $t8.Body.id $alice @("COMPLETED") 60 | Select-Object status
Get-Balance $a.id $alice                                    # exactly 10 lower: moved once
```
Say: commands wait safely in Kafka, and when the service returns the work finishes. If a service stays down for longer, the
transfer service retries on a schedule and alerts ops (see scenario A4 in `testing-guide.md`).

### Demo 9: The books balance, and the database defends itself

```
(Invoke-Api GET "$LEDGER/ledger/integrity" $ops).Body       # balanced : True, netSum : 0
```
From `infra`:
```
docker compose exec ledger-db psql -U ledger -d ledger -c "update ledger_entries set amount = 1;"
```
Expected: `ERROR: ledger_entries is append-only`. Say: even someone with database access cannot rewrite history.
(With option B use the same command; the databases are containers in both options.)

### Closing

Run `.\scripts\e2e.ps1` once more and show `Failed: 0`. Say what is not built: a user interface (it is API-first), real email
or SMS delivery (notifications are stored and logged), and the cloud deployment (Kubernetes, CI/CD, AWS).

## 5. Stop and reset

| Goal | Command |
|------|---------|
| Stop services run from Maven | Ctrl+C in each window |
| Stop the infrastructure, keep the data | from `infra`: `docker compose down` |
| Stop everything including containers, keep the data | from `infra`: `docker compose --profile apps down` |
| Delete all data and start clean | from `infra`: `docker compose --profile apps down -v` |

After deleting the data, start from step 2.

## 6. When something goes wrong

| Symptom | First thing to check |
|---------|----------------------|
| `docker` commands fail to connect | Docker Desktop is not running: start it and wait for the engine |
| Tests fail with "Could not find a valid Docker environment" | Docker is stopped, or `docker-java.properties` is missing (see `testing-guide.md`) |
| A service will not start: port in use | An earlier copy is still running: find it with `Get-NetTCPConnection -LocalPort 8085 -State Listen` |
| 401 from every call | Your token expired (5 minutes): run the `Get-Token` lines again |
| A transfer sits in a status | The troubleshooting table in `testing-guide.md` (section 5) |
| Behaviour looks old after a code change | A service is running old code: rebuild, then restart it |
