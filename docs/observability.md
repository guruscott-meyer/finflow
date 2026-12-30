# Metrics, logs and dashboards

Four tools, all running in the Kubernetes cluster next to FinFlow and deployed by Argo CD from `helm/finflow-observability`:

| Tool | Job | Address (after `scripts\k8s-forward.ps1`) |
|------|-----|-------------------------------------------|
| **Prometheus** | Reads the numbers (metrics) from every service every 15 seconds, keeps 24 hours, and checks the alert rules | http://localhost:9090 |
| **Loki** | Stores the logs, searchable by service and text, for 3 days | (reached through Grafana) |
| **Alloy** | Collects the logs of every FinFlow pod and sends them to Loki | (none) |
| **Grafana** | Draws it all: dashboards, log search, alert list. Jaeger (traces) is connected too | http://localhost:3000, login `admin` / `admin` |

```
 services ──/actuator/prometheus──▶ Prometheus ──┐
                                                 ├──▶ Grafana ◀── Jaeger (traces)
 pods' logs ──▶ Alloy ──▶ Loki ──────────────────┘
```

Grafana ties the three kinds of data together: a log line shows a **TraceID** link that opens that transfer's trace in
Jaeger, and a trace has a button that shows the log lines written while it ran.

## 1. Switch it on

1. **Check the code builds and the new tests pass** (they need Docker, as before):
   ```
   mvn clean install
   .\scripts\check-charts.ps1
   ```
2. **Commit and push.** Bring your folder up to date first, since Jenkins adds commits:
   ```
   git pull --rebase origin main
   git add -A
   git commit -m "Add metrics, logs and dashboards"
   git push origin main
   ```
3. **Jenkins builds new images** (the services now publish metrics, which needs new code) and Argo CD rolls them out. Watch it as usual.
4. **Tell Argo CD about the new application.** `argocd\bootstrap.yaml` changed, and that file is not watched, so apply it once:
   ```
   kubectl apply -f argocd\bootstrap.yaml
   ```
   A new application, `finflow-observability`, appears on the Argo CD screen. It pulls four public images, so it needs the internet and
   a minute or two. This step does not have to wait for the Jenkins build.
5. **Open it:**
   ```
   .\scripts\k8s-forward.ps1
   ```
   then http://localhost:3000. The **FinFlow overview** dashboard is the home page. The first minute shows gaps while data arrives.

**Memory:** the four tools use about 1 GB more. If Docker is already tight, raise its memory a little (see `docs\cicd.md`, part 1).

## 2. The dashboards

In Grafana, open **Dashboards**, folder **FinFlow**.

**FinFlow overview** (home). Top row, left to right:

| Tile | Meaning | Normal |
|------|---------|--------|
| Services up | How many of the five services answer | 5, green |
| Transfers in flight | Transfers waiting for an answer from another service | 0 to a few |
| Oldest transfer waiting | Longest wait of any unfinished transfer | a few seconds |
| Stuck transfers | Transfers the retries could not move (ops are alerted) | 0 |
| Ledger | **Balanced** while every journal sums to zero | Balanced, green |
| Dead-lettered (1h) | Messages that failed every retry and were parked | 0 |

Below: transfers by status over time, transfer outcomes per 5 minutes, fraud flags by rule, requests per second, failed requests,
95th-percentile response time, the outbox backlog, Kafka consumer lag, and a live list of warnings and errors.

**FinFlow: one service in detail.** Pick a service at the top: memory, CPU, threads, garbage collection, database connections,
restarts, busiest endpoints and their response times, Kafka messages read, and that service's logs.

**FinFlow logs.** All logs, filterable by service and by any text, with log volume and errors per minute above.

## 3. Try it

Generate some activity first: `.\scripts\e2e.ps1` (or any transfer you make by hand). Then:

- **Watch a transfer.** On the overview, the transfers-in-flight chart rises and falls; **Transfer outcomes** shows completions.
- **Trigger the fraud rule.** Send a transfer of 60000 (above the 50000 limit): **Transfers flagged by fraud** shows `AMOUNT_THRESHOLD`.
- **Follow a log line to its trace.** Open **FinFlow logs**, click a line that mentions a transfer, click the **TraceID** link beside
  the line's fields: Jaeger opens that trace. In Jaeger, the **Logs for this span** button comes back to the logs.
- **Make an alert fire.** Argo CD would put a stopped service straight back, which is the point of it, so pause it first:
  1. In the Argo CD screen, open `account-service`, **App Details**, **Disable Auto-Sync**.
  2. `kubectl scale deployment/account-service -n finflow --replicas=0`
  3. Within 2 minutes, **Services up** turns yellow and, in Grafana, **Alerting, Alert rules** shows `ServiceDown` firing. Send a transfer, and it
     waits in `PENDING`: **Oldest transfer waiting** climbs, and after 5 minutes `TransferSlow` fires.
  4. Put it back: `kubectl scale deployment/account-service -n finflow --replicas=1`, then **Enable Auto-Sync** again.

## 4. What is measured

Every service publishes the standard numbers (memory, CPU, threads, garbage collection, database connections, HTTP requests with response
times, Kafka reads). On top of that, FinFlow publishes its own:

| Metric | From | Meaning |
|--------|------|---------|
| `finflow_transfers_in_flight{status}` | transfer | Unfinished transfers, by status |
| `finflow_transfers_by_status{status}` | transfer | All transfers, by status |
| `finflow_transfers_oldest_in_flight_seconds` | transfer | Longest wait of an unfinished transfer |
| `finflow_transfers_escalated` | transfer | Unfinished transfers escalated to ops |
| `finflow_ledger_journals`, `_entries` | ledger | Size of the ledger |
| `finflow_ledger_net_sum` | ledger | Sum of all entries. Must be 0 |
| `finflow_ledger_unbalanced_journals`, `_incomplete_journals` | ledger | Must be 0 |
| `finflow_fraud_flags{reason}` | fraud | Flagged transfers, by rule |
| `finflow_outbox_pending`, `finflow_outbox_oldest_pending_seconds` | account, transfer, fraud | Messages saved but not yet sent to Kafka |
| `finflow_messages_dead_lettered_total{topic}` | all with Kafka listeners | Messages parked in a `.DLT` topic |

The numbers that come from the database are read every 15 to 30 seconds and are the same in every copy of a service, so dashboards
take the maximum across copies, not the sum.

## 5. Alert rules

They are evaluated by Prometheus and listed in Grafana (**Alerting, Alert rules**) and at http://localhost:9090/alerts. There is no
Alertmanager, so nothing is sent by email or chat: that comes with the AWS setup.

| Alert | Fires when |
|-------|-----------|
| ServiceDown | A service has not answered for 2 minutes |
| NoServicesReporting | No service answers at all for 5 minutes |
| TransferStuck | A transfer was escalated to ops |
| TransferSlow | A transfer has waited over 5 minutes |
| ReversalFailed | A flagged transfer could not be reversed |
| LedgerOutOfBalance | A journal does not sum to zero (should be impossible) |
| MessagesDeadLettered | A message was parked in a dead-letter topic in the last 10 minutes |
| OutboxBacklog | The oldest unsent message is over 2 minutes old |
| KafkaConsumerLag | A service is over 500 messages behind for 5 minutes |
| HighErrorRate | Over 5% of a service's requests fail, for 5 minutes |
| HighLatency | 95% of a service's requests take over a second, for 5 minutes |

## 6. When something goes wrong

| Symptom | What to check |
|---------|---------------|
| Panels say "No data" | Open http://localhost:9090/targets. Each service should be `UP` |
| A target is `DOWN` with `404` | That service still runs an image from before this change. Wait for Jenkins and Argo CD to finish, or check the `Verify deployment` stage |
| A target is `DOWN` with `401` | The security module change has not reached that service (same cause) |
| No targets at all | The pods lack the `prometheus.io/scrape` annotation: check `kubectl get pod <pod> -n finflow -o yaml`, and that Argo CD synced the services |
| Overview shows data but the business tiles are empty | The services run old images. The tiles with a database query appear 10 to 15 seconds after a new service starts |
| Response-time charts are empty | They need traffic, and the new images (they switch on the latency histograms) |
| Fraud chart is empty | Nothing has been flagged yet: send a transfer above 50000 |
| No logs in Grafana | `kubectl logs deploy/alloy -n finflow` shows whether it can read the pods; `kubectl logs deploy/loki -n finflow` shows whether Loki accepts them |
| `finflow-observability` is red in Argo CD | Click it: usually an image that cannot be pulled (internet) or a typo in a file. Run `.\scripts\check-charts.ps1` |
| Grafana refuses the login | `admin` / `admin`, set in `helm/finflow-observability/values.yaml` |

## 7. What is simplified, and what changes in production

| Here | In production |
|------|---------------|
| Data lives in the pods: a restart starts with empty graphs | Prometheus and Loki on persistent storage (or managed services: Amazon Managed Prometheus and Grafana; Loki on S3) |
| Rules only visible in Grafana | An Alertmanager sending to email, chat or a paging service |
| `/actuator/prometheus` needs no login | Still unreachable from outside (the load balancer routes only API paths), plus a network policy so only Prometheus may read it |
| Grafana `admin` / `admin` | Single sign-on through Keycloak, and a real password in a secret |
| Only the FinFlow services are measured | Also exporters for Kafka, Postgres and the nodes (or the managed services' own metrics) |
| One copy of each tool | Replicated, with retention measured in weeks |
