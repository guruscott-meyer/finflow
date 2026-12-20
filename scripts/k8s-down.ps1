<#
 Removes FinFlow from the local Kubernetes cluster.
   .\scripts\k8s-down.ps1               removes the services and infrastructure, keeps the data volumes
   .\scripts\k8s-down.ps1 -DeleteData   removes everything including all data (accounts, transfers, ledger)
#>
param(
    [string]$Namespace = "finflow",
    [switch]$DeleteData
)

$services = @("account-service", "transfer-service", "ledger-service", "fraud-detection-service", "notification-service")

& "$PSScriptRoot\k8s-forward.ps1" -Stop

foreach ($svc in $services) {
    helm uninstall $svc --namespace $Namespace 2>$null
}
helm uninstall finflow-infra --namespace $Namespace 2>$null

if ($DeleteData) {
    kubectl delete namespace $Namespace
    Write-Host "Everything, including the data, is gone."
} else {
    Write-Host "Removed. The data volumes were kept: deploying again brings the data back. Use -DeleteData to wipe it."
}
