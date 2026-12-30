<#
 Checks the Helm charts the same way the pipeline does, without needing a cluster:
 lint, and render every chart (including with the AWS example values) to make sure the templates are valid.
 Needs Helm.   Run from the finflow folder:   .\scripts\check-charts.ps1
#>
$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$helm = Join-Path $root "helm"
$infra = Join-Path $helm "finflow-dev-infra"
$observability = Join-Path $helm "finflow-observability"
$chart = Join-Path $helm "finflow-service"
$common = Join-Path (Join-Path $helm "values") "common.yaml"
$aws = Join-Path (Join-Path $helm "values") "aws-example.yaml"
$services = @("account-service", "transfer-service", "ledger-service", "fraud-detection-service", "notification-service")

function Run([scriptblock]$Command, [string]$Failure) {
    & $Command
    if ($LASTEXITCODE -ne 0) { throw $Failure }
}

if (-not (Get-Command helm -ErrorAction SilentlyContinue)) {
    throw "helm was not found. Install it with: winget install Helm.Helm (then open a new PowerShell window)."
}

Write-Host "== finflow-dev-infra" -ForegroundColor Cyan
Run { helm lint $infra } "The infrastructure chart has errors."
Run { helm template finflow-infra $infra | Out-Null } "The infrastructure chart does not render."

Write-Host "== finflow-observability" -ForegroundColor Cyan
Run { helm lint $observability } "The observability chart has errors."
Run { helm template finflow-observability $observability | Out-Null } "The observability chart does not render."

foreach ($svc in $services) {
    Write-Host ("== " + $svc) -ForegroundColor Cyan
    $own = Join-Path (Join-Path $helm "values") ($svc + ".yaml")
    Run { helm lint $chart -f $common -f $own } ("The chart for " + $svc + " has errors.")
    Run { helm template $svc $chart -f $common -f $own | Out-Null } ("The chart for " + $svc + " does not render.")
    Run { helm template $svc $chart -f $common -f $own -f $aws | Out-Null } ("The chart for " + $svc + " does not render with the AWS example values.")
}

Write-Host ""
Write-Host "All charts lint and render cleanly." -ForegroundColor Green
