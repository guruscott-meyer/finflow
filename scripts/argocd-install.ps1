<#
 Installs Argo CD into your local Kubernetes cluster (Docker Desktop) and tells it to deploy FinFlow
 from your GitHub repository: the infrastructure (Postgres, Kafka, Keycloak, Jaeger) and the five services.

 Before running it:
   1. Kubernetes is enabled in Docker Desktop and Helm is installed (docs\cicd.md, part 1).
   2. scripts\cicd-up.ps1 has finished (it saves your GitHub token in cicd\.env).
   3. Nothing from scripts\k8s-up.ps1 is installed (run scripts\k8s-down.ps1 -DeleteData first if it is).

 Run from the finflow folder:   .\scripts\argocd-install.ps1
#>
param([switch]$AnyContext)

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$cicd = Join-Path $root "cicd"
$envFile = Join-Path $cicd ".env"

function Step([string]$Text) {
    Write-Host ""
    Write-Host ("== " + $Text) -ForegroundColor Cyan
}

function Run([scriptblock]$Command, [string]$Failure) {
    & $Command
    if ($LASTEXITCODE -ne 0) { throw $Failure }
}

Step "Checking the tools and the cluster"
foreach ($tool in @("kubectl", "helm")) {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) { throw ($tool + " was not found. Install it, then open a new PowerShell window.") }
}
$context = kubectl config current-context 2>$null
if (-not $context) { throw "kubectl has no current cluster. Is Kubernetes enabled in Docker Desktop?" }
Write-Host ("Cluster: " + $context)
if (-not $AnyContext -and $context -notmatch "^(docker-desktop|desktop-.*|kind-.*|minikube)$") {
    throw ("The current kubectl context is '" + $context + "', which does not look like a local cluster. Use -AnyContext if you are sure.")
}
kubectl cluster-info *> $null
if ($LASTEXITCODE -ne 0) { throw "The cluster does not answer. Wait until Kubernetes shows as running in Docker Desktop." }

if (-not (Test-Path $envFile)) { throw "cicd\.env was not found. Run scripts\cicd-up.ps1 first." }
$line = Get-Content $envFile | Where-Object { $_ -match "^GITHUB_TOKEN=.+" } | Select-Object -First 1
if (-not $line) { throw "No GitHub token in cicd\.env. Run scripts\cicd-up.ps1 first." }
$token = ($line -replace "^GITHUB_TOKEN=", "").Trim()
$userLine = Get-Content $envFile | Where-Object { $_ -match "^GITHUB_USER=.+" } | Select-Object -First 1
$githubUser = "guruscott-meyer"
if ($userLine) { $githubUser = ($userLine -replace "^GITHUB_USER=", "").Trim() }

Step "Installing Argo CD (a few minutes)"
Run { helm repo add argo https://argoproj.github.io/argo-helm --force-update } "Could not add the Argo Helm repository (is the internet reachable?)."
Run { helm repo update } "Could not update the Helm repositories."
Run {
    helm upgrade --install argocd argo/argo-cd --namespace argocd --create-namespace `
        -f (Join-Path $cicd "argocd-values.yaml") --wait --timeout 10m
} "Argo CD did not become ready. Look with: kubectl get pods -n argocd"

Step "Giving Argo CD access to the repository on GitHub"
$secret = @"
apiVersion: v1
kind: Secret
metadata:
  name: finflow-repo
  namespace: argocd
  labels:
    argocd.argoproj.io/secret-type: repository
stringData:
  type: git
  url: https://github.com/guruscott-meyer/finflow.git
  username: $githubUser
  password: $token
"@
$secret | kubectl apply -f -
if ($LASTEXITCODE -ne 0) { throw "Could not create the repository secret." }

Step "Telling Argo CD what to deploy"
Run { kubectl apply -f (Join-Path $root "argocd\bootstrap.yaml") } "Could not apply argocd\bootstrap.yaml."

Step "Done"
$encoded = kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath="{.data.password}"
$password = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($encoded))
Write-Host "Argo CD is installed and has started deploying FinFlow."
Write-Host ""
Write-Host "  Open its screen:  .\scripts\argocd-open.ps1      then  https://localhost:8443"
Write-Host "  User:             admin"
Write-Host ("  Password:         " + $password)
Write-Host ""
Write-Host "If Jenkins has not published the first images yet, the FinFlow pods cannot start (that is normal)."
Write-Host "Watch the build at http://localhost:8088"
