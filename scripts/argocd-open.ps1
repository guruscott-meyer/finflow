<#
 Makes the Argo CD screen reachable at https://localhost:8443 (your browser will warn about the
 certificate: this is a local installation, so continue).
   .\scripts\argocd-open.ps1          start
   .\scripts\argocd-open.ps1 -Stop    stop
#>
param([switch]$Stop)

$pidFile = Join-Path $PSScriptRoot ".argocd-forward.pid"

if (Test-Path $pidFile) {
    foreach ($line in Get-Content $pidFile) {
        if ($line -match "^\d+$") { Stop-Process -Id ([int]$line) -ErrorAction SilentlyContinue }
    }
    Remove-Item $pidFile -ErrorAction SilentlyContinue
}
if ($Stop) {
    Write-Host "Stopped."
    return
}

$kubectl = (Get-Command kubectl).Source
$arguments = @("port-forward", "--namespace", "argocd", "svc/argocd-server", "8443:443")
$process = Start-Process -FilePath $kubectl -ArgumentList $arguments -WindowStyle Hidden -PassThru
$process.Id | Set-Content $pidFile

$encoded = kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath="{.data.password}" 2>$null
Start-Sleep -Seconds 3
Write-Host "Argo CD:   https://localhost:8443"
Write-Host "User:      admin"
if ($encoded) {
    Write-Host ("Password:  " + [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($encoded)))
}
Write-Host "Stop with: .\scripts\argocd-open.ps1 -Stop"
