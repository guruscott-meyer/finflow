# CI/CD: Jenkins builds, Argo CD deploys (code on GitHub)

Jenkins, the Docker registry and Kubernetes all run on your own machine, in Docker. The code lives on GitHub:
https://github.com/guruscott-meyer/finflow

```
  you ── git push ──▶  GitHub  ◀── Jenkins checks every 2 minutes
                          ▲  │            │ builds + tests, then publishes images
       Jenkins writes the │  │            ▼
       new image version ─┘  │      Registry (localhost:5001)
       back to GitHub        │            │
                             │            │ pulls images
                  Argo CD watches         ▼
                             └────▶  Kubernetes cluster runs FinFlow
                                     (5 services + Postgres, Kafka, Keycloak, Jaeger)
```

| Part | Does | Runs as |
|------|------|---------|
| **GitHub** | Holds the code and the deployment files | github.com |
| **Registry** | Stores the Docker images Jenkins builds | Docker container, localhost:5001 |
| **Jenkins** | Compiles, tests, checks the Helm charts, builds and publishes the images, then records the new image version in Git | Docker container, http://localhost:8088 |
| **Argo CD** | Watches Git and makes the cluster match it: the infrastructure (Postgres, Kafka, **Keycloak** with the finflow realm, Jaeger) and the five services, all installed with the **Helm** charts in `helm\` | Inside Kubernetes, https://localhost:8443 |

The hand-over is just a Git commit. Jenkins never deploys anything itself. When it writes `sha-1a2b3c4` into
`helm\values\tags\account-service.yaml` and pushes, Argo CD sees the change and rolls out that version. To go back to an
older version, you revert that commit.

## 1. What you need first

**Resources.** Kubernetes with the whole system, plus Jenkins and Argo CD, is the heaviest thing we have built. Give Docker
Desktop **at least 12 GB of memory and 4 CPUs** (Settings, Resources; or `memory=12GB` under `[wsl2]` in
`C:\Users\scttm\.wslconfig`, then `wsl --shutdown` and restart Docker Desktop). You also need about 30 GB of free disk. If your
machine cannot spare that, the order below spreads the load out.

**Tools** (install once):
1. Docker Desktop, running.
2. **Kubernetes in Docker Desktop:** Settings, Kubernetes, Enable (choose *kubeadm*), Apply. Wait until it shows as running.
3. **Helm:** `winget install Helm.Helm`, then open a new PowerShell window.
4. **Git:** `git --version` should answer.

Check:
```
docker version
kubectl config current-context      # docker-desktop
kubectl get nodes                   # one node, Ready
helm version
git --version
```

## 2. Create a GitHub access token

Jenkins needs to read your repository and **push** the deployment commit; Argo CD needs to read it. Both use one access token.

1. On GitHub: your profile picture, **Settings**, **Developer settings**, **Personal access tokens**, **Fine-grained tokens**,
   **Generate new token**.
2. Name: `finflow-jenkins`. Expiration: 90 days is fine.
3. **Repository access:** *Only select repositories*, and choose `finflow`.
4. **Repository permissions:** set **Contents** to **Read and write**. (Metadata, read-only, is added for you.)
5. Generate the token and **copy it now**: GitHub shows it only once.

(If you prefer a classic token: Tokens (classic), scope `repo`.)

`scripts\cicd-up.ps1` asks you to paste it the first time, checks that it works and can write, and saves it in `cicd\.env`
(Git ignores that file). When the token expires, create a new one and run `cicd-down.ps1 -ForgetToken` and then `cicd-up.ps1`.

## 3. Put the files in place and push them

New in this round: `Jenkinsfile`, the `cicd\` folder, the `argocd\` folder, `helm\values\tags\` (five small files), and in
`scripts\`: `cicd-up.ps1`, `cicd-down.ps1`, `argocd-install.ps1`, `argocd-open.ps1`. Replace `.gitignore` and `.dockerignore`
(or add the new lines), and `docs\cicd.md`. `.github\dependabot.yml` is optional (section 11).

Clean up what this replaces:
- If you copied `.github\workflows\pipeline.yml` from the GitHub Actions version, **delete it**. Jenkins does that job now.
- If you installed FinFlow with `scripts\k8s-up.ps1`, remove it first, because Argo CD would clash with those releases:
  `.\scripts\k8s-down.ps1 -DeleteData`
- Stop any other copy of the system (`docker compose --profile apps down` from `infra`), so ports and memory are free.

Commit, and push to GitHub:
```
git add -A
git commit -m "Add Jenkins and Argo CD"
git remote add origin https://github.com/guruscott-meyer/finflow.git     # skip if you already have it
git branch -M main
git push -u origin main
```
(Git may open a browser window to sign you in to GitHub. If the folder is not a Git repository yet, run `git init` first.)

The repository holds only development passwords (`admin`, `alice123`, the dev database passwords). No real secrets, and you
must never add any. Private is the safer choice for the repository.

## 4. Start Jenkins and the registry

```
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
Unblock-File scripts\*.ps1
.\scripts\cicd-up.ps1
```
It checks that your code is committed and that GitHub's `main` has the same commit, asks for the token (the first time) and checks that
it can read and write the repository, prepares a copy of your cluster login for Jenkins, starts the registry, and builds and
starts Jenkins (the first time it builds the Jenkins image: several minutes).

| | Address | Login |
|---|---------|-------|
| Jenkins | http://localhost:8088 | finflow / finflow-dev |
| Registry | localhost:5001 | none |

Jenkins is already configured (no setup wizard): it has the job **FinFlow**, which checks GitHub every 2 minutes and builds
every branch that has a `Jenkinsfile`. Within a couple of minutes the `main` branch starts building. You can also open FinFlow
and click **Scan Multibranch Pipeline Now**.

## 5. The first build

Open FinFlow, then `main`. The first build takes **20 to 40 minutes** (it downloads the Maven libraries and builds five images;
later builds are faster). Its stages:

1. **Prepare**: reads the commit.
2. **Verify** (two at once): **Build and test** runs `mvn clean verify` with the same Docker-based tests as before; **Check the Helm charts** lints and validates every chart.
3. **Build images**, one at a time.
4. **Publish images** to the registry.
5. **Update deployment files**: writes the new image version into `helm\values\tags\`, commits it as `ci: deploy sha-... [skip ci]` and pushes it to GitHub. The `[skip ci]` stops that commit from starting another build.
6. **Verify deployment (Argo CD)**: asks Argo CD to look at Git right away, then waits until all six applications are synced and healthy. If Argo CD is not installed yet, this stage turns **yellow** (unstable) and says so. That is expected on the first build.
7. **End-to-end test**: only if you tick `RUN_E2E` when you start the build.

*Build with Parameters* lets you tick `SKIP_TESTS` (much faster, nothing tested) or `RUN_E2E`.

## 6. Install Argo CD

On a machine with limited memory, **wait until the first build has finished** before this step, so that Maven and Kubernetes do not
fight for memory. Argo CD then starts everything with the images Jenkins already published.

```
.\scripts\argocd-install.ps1
.\scripts\argocd-open.ps1
```
The install script adds Argo CD to the cluster, gives it read access to your GitHub repository (using the same token), and applies
`argocd\bootstrap.yaml`, which defines what to deploy. It prints the admin password. Open https://localhost:8443 (accept the
certificate warning), user `admin`.

You will see six applications: `finflow-infra` (Postgres, Kafka, Keycloak, Jaeger) and the five services. They turn green over the
next few minutes. Watch the pods too:
```
kubectl get pods -n finflow -w
```
The services restart a few times while the databases and Kafka come up. That is normal.

## 7. Use the running system

The system is now running in Kubernetes. Make it reachable on the usual ports and run the same checks as always:
```
.\scripts\k8s-forward.ps1
.\scripts\e2e.ps1
```
Keycloak (loaded with the finflow realm by the infrastructure chart) is on localhost:8080 through the forward, so every command in
`runbook.md` works unchanged.

## 8. Make a change and watch it deploy

1. Jenkins added a commit to GitHub, so bring your folder up to date first:
   ```
   git pull --rebase origin main
   ```
2. Change something harmless, for example a log message in `LedgerEventListener`, then:
   ```
   git add -A
   git commit -m "Change a log message"
   git push origin main
   ```
3. Within 2 minutes Jenkins starts a build. Watch it. At the end it commits the new image version.
4. On the Argo CD screen the ledger service shows *Syncing*, then a new pod replaces the old one with no downtime. Confirm:
   `kubectl get pods -n finflow -l app.kubernetes.io/name=ledger-service`
5. **Roll back** by reverting Jenkins's last `ci: deploy ...` commit (`git pull --rebase origin main`, `git revert <that commit>`, `git push origin main`). Argo CD deploys the previous version.

**Self-healing.** Argo CD keeps the cluster equal to Git. Try changing it by hand:
```
kubectl scale deployment/account-service -n finflow --replicas=3
```
Within a few minutes Argo CD puts it back to what Git says. Anything you want to keep must be changed in Git.

## 9. Stop and reset

| Goal | Command |
|------|---------|
| Stop Jenkins and the registry, keep their data | `.\scripts\cicd-down.ps1` |
| Same, and delete the build history and published images | `.\scripts\cicd-down.ps1 -DeleteData` |
| Also forget the saved GitHub token | add `-ForgetToken` |
| Close the Argo CD screen | `.\scripts\argocd-open.ps1 -Stop` |
| Remove Argo CD and FinFlow from the cluster | `helm uninstall argocd -n argocd`, then `kubectl delete namespace finflow argocd` (Argo CD first: while it exists, it recreates FinFlow) |

## 10. When something goes wrong

| Symptom | What to check |
|---------|---------------|
| `cicd-up.ps1` says there are uncommitted changes | Commit them (`git add -A; git commit -m "..."`). Jenkins and Argo CD only see commits |
| It says GitHub has no `main`, or you have commits GitHub does not | It prints the exact `git push` or `git pull --rebase` command to run |
| It says the token was rejected | See the checklist just below this table. It asks again, up to three times |
| It says the token cannot write | Create a new token with **Contents: Read and write** on the `finflow` repository (part 2) |
| Jenkins shows no FinFlow job, or no build starts | `docker compose -f cicd\docker-compose.yml logs jenkins`. Then open the job, click *Scan Multibranch Pipeline Now* and read its *Scan Log* |
| The scan says authentication failed | The token in `cicd\.env` is wrong or expired: `cicd-down.ps1 -ForgetToken`, then `cicd-up.ps1` |
| Build and test fails with a Docker error | Docker memory is too low or Docker is overloaded (part 1). Rerun, or use `SKIP_TESTS` to separate a Docker problem from a test failure |
| Image build crashes with `EOF` | Docker ran out of memory. Raise it, and make sure nothing else is running |
| Pipeline fails at *Update deployment files* with a push error | The token cannot write, or `main` on GitHub is protected so that direct pushes are refused (section 11) |
| *Verify deployment* is yellow | Argo CD is not installed, or Jenkins cannot reach the cluster. The deployment itself is unaffected |
| *Verify deployment* times out | Open the failing application in Argo CD: it shows which resource is unhealthy. Then `kubectl describe pod ...` |
| Pods in `ImagePullBackOff` | The cluster cannot pull `localhost:5001/...`. Check `curl http://localhost:5001/v2/_catalog` lists the images. With Docker Desktop's *kind* cluster type instead of *kubeadm*, `localhost` means something else: switch to kubeadm |
| Argo CD application says `ComparisonError` | It cannot read the repository: check `kubectl -n argocd get secret finflow-repo`, and that the token has not expired |
| An application stays `OutOfSync` | Click it in Argo CD, then *App Diff*, to see exactly what differs, and tell me |

### A rejected token: checklist

The script tells you how many characters it received and what kind of token it looks like, without showing the token.

- A fine-grained token starts with `github_pat_` and is about 90 characters long. A classic token starts with `ghp_` and is 40. If the
  length or the start is different, you pasted something else (the token's *name*, a password, or part of it).
- GitHub shows the token only once, right after you click **Generate token**. If you left that page, create a new one.
- Paste with right-click in the prompt (nothing appears on screen even when it works), then press Enter. If you are unsure the paste
  worked, run `.\scripts\cicd-up.ps1 -GitHubToken "github_pat_..."` with the token inside the quotes.
- Test the token by itself, with no script:
  ```
  curl.exe -s -H "Authorization: Bearer YOUR_TOKEN" https://api.github.com/user
  ```
  A working token prints your account details (`"login": "guruscott-meyer"`). A bad one prints `Bad credentials`.
- Check that the token has not expired (Settings, Developer settings, Personal access tokens), and that for a fine-grained token the
  *Resource owner* is `guruscott-meyer` and the repository `finflow` is selected.

## 11. About GitHub

- **Webhooks:** GitHub cannot call a Jenkins on your laptop, so Jenkins asks GitHub every 2 minutes instead. A build starts within
  2 minutes of a push. (A tunnel such as ngrok would allow instant webhooks; not needed here.)
- **Branch protection:** Jenkins pushes the deployment commit straight to `main`. If you turn on "require a pull request" for
  `main`, that push is refused. Either allow the token's owner to bypass the rule, or tell me and I will move the deployment files
  to a separate branch or repository, which is the cleaner production setup.
- **Branches:** Jenkins builds every branch you push (build, test, charts, images), but only `main` publishes and deploys. Pull
  requests are built as their branches; Jenkins does not report back to the pull request.
- **Dependabot:** `.github\dependabot.yml` makes GitHub open pull requests for newer libraries and base images. Jenkins builds each
  of those branches, so you see whether an update is safe before merging. Delete the file if you do not want them.
- **Token safety:** the token can change your repository. It is stored in `cicd\.env` (ignored by Git), inside Jenkins, and in a
  Kubernetes secret that Argo CD uses. Give it only the one repository, and set an expiry.

## 12. What is simplified, and what changes in production

| Here | In production |
|------|---------------|
| Jenkins as `root` with the Docker socket mounted, passwords in a file | A Jenkins with separate build agents, real credentials, access control |
| Registry without login, over plain HTTP | Amazon ECR (images are scanned on push, a BRD requirement), pulled with IAM roles |
| One personal token for Jenkins and Argo CD | A GitHub App or deploy keys, one per tool, with the least access |
| Argo CD with its first admin password | Single sign-on and role-based access, running on the production cluster |
| Docker Desktop Kubernetes | Amazon EKS across three zones (the Terraform step) |
| The pipeline writes image versions into the same repository | Often a separate deployment repository, so builds and deployments have separate access |
| No image vulnerability scanner in the pipeline | ECR scanning, plus a scanner step pinned to a verified version |
