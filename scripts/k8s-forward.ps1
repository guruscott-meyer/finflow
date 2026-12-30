<#
 Makes the services running in Kubernetes reachable on the same localhost ports as before, so that
 the end-to-end script and the demos work unchanged:
   8080 Keycloak   8081-8085 the five services   16686 Jaeger   3000 Grafana   9090 Prometheus

 Start:  .\scripts\k8s-forward.ps1
 Stop:   .\scripts\k8s-forward.ps1 -Stop
 A forward stops working when its pod restarts. If a port stops answering, run the script again.
#>
param(
    [string]$Namespace = "finflow",
    [switch]$Stop
)

$pidFile = Join-Path $PSScriptRoot ".k8s-forward.pids"

function Stop-Forwards {
    if (Test-Path $pidFile) {
        foreach ($line in Get-Content $pidFile) {
            if ($line -match "^\d+$") {
                Stop-Process -Id ([int]$line) -ErrorAction SilentlyContinue
            }
        }
        Remove-Item $pidFile -ErrorAction SilentlyContinue
    }
}

# Always clear forwards from an earlier run first, otherwise the ports would still be taken.
Stop-Forwards
if ($Stop) {
    Write-Host "Port-forwards stopped."
    return
}

$kubectl = (Get-Command kubectl).Source
$targets = @(
    @("keycloak", 8080),
    @("account-service", 8081),
    @("transfer-service", 8082),
    @("ledger-service", 8083),
    @("fraud-detection-service", 8084),
    @("notification-service", 8085),
    @("jaeger", 16686),
    @("grafana", 3000),
    @("prometheus", 9090)
)

$started = @()
foreach ($target in $targets) {
    $name = $target[0]
    $port = $target[1]
    $arguments = @("port-forward", "--namespace", $Namespace, ("svc/" + $name), ($port.ToString() + ":" + $port.ToString()))
    $process = Start-Process -FilePath $kubectl -ArgumentList $arguments -WindowStyle Hidden -PassThru
    $started += $process.Id
}
$started | Set-Content $pidFile

Start-Sleep -Seconds 4
foreach ($target in $targets) {
    $open = Test-NetConnection -ComputerName localhost -Port $target[1] -InformationLevel Quiet -WarningAction SilentlyContinue
    if ($open) {
        Write-Host ("  OK    " + $target[0] + " on localhost:" + $target[1]) -ForegroundColor Green
    } else {
        Write-Host ("  WAIT  " + $target[0] + " on localhost:" + $target[1] + " (is its pod ready? kubectl get pods -n " + $Namespace + ")") -ForegroundColor Yellow
    }
}
Write-Host ""
Write-Host "Leave this running. Stop with: .\scripts\k8s-forward.ps1 -Stop"
