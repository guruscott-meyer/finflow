<#
 Stops Jenkins and the registry.
   .\scripts\cicd-down.ps1               stops them and keeps everything (build history, published images)
   .\scripts\cicd-down.ps1 -DeleteData   also deletes the build history and the published images
   .\scripts\cicd-down.ps1 -ForgetToken  also deletes the saved GitHub token (cicd\.env)
#>
param(
    [switch]$DeleteData,
    [switch]$ForgetToken
)

$root = Split-Path -Parent $PSScriptRoot
$cicd = Join-Path $root "cicd"
$composeFile = Join-Path $cicd "docker-compose.yml"

if ($DeleteData) {
    docker compose --project-directory $cicd -f $composeFile down -v
    Write-Host "Stopped and deleted the build history and published images."
} else {
    docker compose --project-directory $cicd -f $composeFile down
    Write-Host "Stopped. The data was kept."
}
if ($ForgetToken) {
    Remove-Item (Join-Path $cicd ".env") -ErrorAction SilentlyContinue
    Write-Host "The saved GitHub token was deleted."
}
