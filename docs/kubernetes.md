# Running FinFlow on Kubernetes

This runs the same five services on a local Kubernetes cluster, packaged with Helm. It is also the shape of the
production deployment on AWS (EKS): the same charts, with different values.

Commands are for Windows PowerShell, run from `finflow` unless stated.

## 1. What you get

| Compose (what you used so far) | Kubernetes (this) |
|--------------------------------|-------------------|
| A container per service | A **Deployment** per service: Kubernetes keeps the wanted number of pods running and replaces any that die |
| `ports:` and service names on the network | A **Service** per service: a stable name (`kafka`, `postgres`, `keycloak`...) in front of the pods |
| `environment:` | A **ConfigMap** for settings and a **Secret** for passwords |
| `healthcheck:` | **Probes**: startup, liveness (restart a stuck pod) and readiness (send no traffic to a pod that is not ready) |
| `docker compose up` | `helm upgrade --install`, one release per service |
| One Postgres container per service | One Postgres with a separate database and login per service (local only; RDS on AWS) |

Folders:

```
helm\finflow-service\     one chart, used once per service (the release name is the service name)
helm\values\              common.yaml (shared), one file per service, aws-example.yaml (a preview of the AWS values)
helm\finflow-dev-infra\   Postgres, Kafka, Keycloak, Jaeger for a local cluster. NOT for production
scripts\k8s-up.ps1        checks everything, then installs the infrastructure and the five services
scripts\k8s-forward.ps1   makes the services reachable on localhost (8080-8085, 16686)
scripts\k8s-down.ps1      removes it again
```

Each service is its own Helm release, so you can upgrade or roll back one service without touching the others.

## 2. Prerequisites (once)

1. **Memory.** Kubernetes plus the whole system needs about 10 GB for Docker. If your PC has 16 GB, put this in
   `C:\Users\scttm\.wslconfig`, then run `wsl --shutdown` and restart Docker Desktop:
   ```
   [wsl2]
   memory=10GB
   ```
2. **Enable Kubernetes:** Docker Desktop, Settings, Kubernetes, Enable (choose *kubeadm*), then Apply. Wait until it shows as running.
3. **Install Helm** (a new PowerShell window afterwards): `winget install Helm.Helm`
4. **Check:**
   ```
   kubectl config current-context     # docker-desktop
   kubectl get nodes                  # one node, Ready
   helm version
   ```
5. **Free the ports and memory.** Stop the compose stack (`docker compose --profile apps down` from `infra`) and any services run
   from Maven. Only one copy of the system should run at a time.

## 3. Build the images

Kubernetes runs the same images as Compose (`finflow/<service>:dev`). From `infra`, one at a time:
```
docker compose --profile apps build account-service
docker compose --profile apps build transfer-service
docker compose --profile apps build ledger-service
docker compose --profile apps build fraud-detection-service
docker compose --profile apps build notification-service
```
The Dockerfile changed slightly: the container user now has a fixed id (10001), so Kubernetes can verify that it is not root.
Rebuild even if you built images before.

## 4. Deploy

```
.\scripts\k8s-up.ps1
```
It checks the tools, that you are pointed at a local cluster, that the images exist, and runs `helm lint` on every chart. Then it
installs the infrastructure and waits for it, and then installs the five services one by one. The first run takes several minutes.
In a second window you can watch:
```
kubectl get pods -n finflow -w
```
Expected: `postgres-0`, `kafka-0`, `keycloak-...`, `jaeger-...` and five service pods, all `1/1 Running`.

## 5. Use it

```
.\scripts\k8s-forward.ps1
.\scripts\e2e.ps1
```
The forward script makes the cluster answer on the same localhost ports as before, so the end-to-end script and every command in
`runbook.md` work unchanged. Leave it running. A forward stops when its pod restarts; if a port stops answering, run the script again.
`.\scripts\k8s-forward.ps1 -Stop` stops them.

## 6. What Kubernetes adds: try these

**Self-healing.** Kill a service's pod and watch it come back:
```
kubectl delete pod -n finflow -l app.kubernetes.io/name=account-service
kubectl get pods -n finflow -w
```
A new pod starts by itself and becomes ready. Re-run `.\scripts\k8s-forward.ps1` (the old forward pointed at the dead pod), then send a
transfer: it works. Messages sent while the pod was down waited in Kafka, as in the Compose demo.

**Scaling out.** Run two copies of the transfer service:
```
kubectl scale deployment/transfer-service -n finflow --replicas=2
kubectl get pods -n finflow -l app.kubernetes.io/name=transfer-service
```
Both pods consume messages: Kafka splits the topic's partitions between them, and the database locks (`SKIP LOCKED`) keep the outbox
publisher and the timeout sweep from doing the same work twice. Run `.\scripts\e2e.ps1` again (it reaches one pod through the forward,
the other still handles part of the Kafka traffic) and everything passes. Put it back with `--replicas=1`. (Helm will also reset it on
the next `helm upgrade`.)

**Changing a setting without rebuilding.** Shorten the saga timeout and watch a zero-downtime rolling restart:
```
helm upgrade transfer-service helm\finflow-service -n finflow -f helm\values\common.yaml -f helm\values\transfer-service.yaml --set image.tag=dev --set-string env.FINFLOW_SAGA_TIMEOUT_SECONDS=10
kubectl rollout status deployment/transfer-service -n finflow
```
A new pod starts and must become ready before the old one stops (`maxUnavailable: 0`). Undo it with `helm rollback transfer-service -n finflow`.

**Looking inside.**
```
kubectl logs -n finflow deploy/transfer-service
kubectl logs -n finflow deploy/transfer-service --previous       # the log of a pod that crashed
kubectl describe pod -n finflow -l app.kubernetes.io/name=ledger-service
kubectl exec -it -n finflow postgres-0 -- psql -U ledger -d ledger -c "select kind, count(*) from journals group by kind;"
```

## 7. Remove it

```
.\scripts\k8s-down.ps1               # remove it, keep the data
.\scripts\k8s-down.ps1 -DeleteData   # remove it and delete all data
```

## 8. Troubleshooting

| Symptom | Cause and fix |
|---------|---------------|
| `ErrImagePull` / `ImagePullBackOff` | The cluster cannot see your local image. Check `docker images finflow/*` lists it. In Docker Desktop, the *containerd image store* setting (General) should be on; the kubeadm cluster type shares the image store. With a separate `kind` cluster, load them: `kind load docker-image finflow/account-service:dev` |
| `CrashLoopBackOff` | Read why: `kubectl logs -n finflow deploy/<service> --previous`. Usual causes: database or Kafka not ready yet (it retries by itself), or a configuration error |
| Pod `Pending` | `kubectl describe pod ...` shows it. Usually not enough memory (raise Docker's memory) or a volume that cannot be created |
| `kafka-0` crashes with `Permission denied` on its data folder | The volume's owner is wrong. Delete it and start again: `.\scripts\k8s-down.ps1 -DeleteData`, then `.\scripts\k8s-up.ps1` |
| `read-only file system` in a pod's log | The service writes somewhere other than `/tmp`. Add `--set securityContext.readOnlyRootFilesystem=false` to the helm command for that service |
| `k8s-up.ps1` stops at `helm lint` | A mistake in a chart. The message names the file and line |
| 401 on every call | The forward for Keycloak (8080) is not running, or tokens expired (5 minutes) |
| A port does not answer | Its forward died (pod restarted): run `.\scripts\k8s-forward.ps1` again |
| Keycloak takes minutes | Normal on first start; wait for `1/1 Ready` |

## 9. From here to AWS (EKS)

The service chart already contains what the BRD's AWS section asks for. It is switched on by values, and `helm\values\aws-example.yaml`
shows them together.

| BRD item | In the chart |
|----------|--------------|
| NFR-AWS-1: spread over 3 zones | `topologySpread`, `replicaCount: 3` |
| NFR-AWS-4: only the load balancer is public | `ingress` (class `alb`), listing only the public paths. `/internal/**` and `/actuator/**` are never listed |
| NFR-AWS-5: IAM roles, no access keys | `serviceAccount.annotations` takes the IRSA role ARN |
| NFR-AWS-6: secrets from Secrets Manager | `secretEnv` reads a Kubernetes Secret; on AWS that Secret is filled from Secrets Manager |
| NFR-AWS-8: scale with load | `autoscaling` (HorizontalPodAutoscaler) |
| NFR-AWS-3: images in ECR | `image.repository` |
| Resilience | `podDisruptionBudget`, readiness probes, rolling updates with no downtime |

What changes on AWS: Postgres becomes RDS, Kafka becomes MSK, the images come from ECR, and the databases' passwords come from
Secrets Manager. What is **not built yet**: the Terraform that creates the cluster, RDS, MSK, ECR and the network; the pipeline
that builds, pushes and deploys (CI/CD); network policies; and metrics dashboards.

## 10. Honest limits

- `finflow-dev-infra` is for local use only: single-node Postgres and Kafka, Keycloak in development mode, passwords in a values file.
- Keycloak announces itself as `localhost:8080`; that is why Keycloak needs the port-forward. A real deployment uses a real host name.
- I could not run Kubernetes or Helm where I wrote this. `k8s-up.ps1` runs `helm lint` before installing so that a mistake in a chart
  shows up quickly and clearly. Expect to fix a small thing or two on the first run.
