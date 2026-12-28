<#
 Starts the local CI toolchain in Docker (a Docker registry and Jenkins) and connects Jenkins to your
 GitHub repository: https://github.com/guruscott-meyer/finflow

 Before running it:
   1. Docker Desktop is running (with about 12 GB of memory, see docs\cicd.md).
   2. Your code is committed AND pushed to GitHub (branch main).
   3. You have a GitHub access token that can read and write that repository (docs\cicd.md, part 2).
      The first time, this script asks you to paste it.

 Run from the finflow folder:   .\scripts\cicd-up.ps1
 Safe to run again: it only does what is missing.

 If pasting into the hidden prompt does not work for you, you can pass the token on the command line instead:
   .\scripts\cicd-up.ps1 -GitHubToken "github_pat_..."
 (Not recommended otherwise: PowerShell keeps a history of what you type.)
#>
param([string]$GitHubToken = "")

$ErrorActionPreference = "Stop"

# Older Windows PowerShell does not use a modern enough TLS version for GitHub unless told to.
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$root = Split-Path -Parent $PSScriptRoot
$cicd = Join-Path $root "cicd"
$composeFile = Join-Path $cicd "docker-compose.yml"
$envFile = Join-Path $cicd ".env"
$kubeconfigFile = Join-Path $cicd "kubeconfig"
$githubUser = "guruscott-meyer"
$apiUrl = "https://api.github.com/repos/guruscott-meyer/finflow"

function Step([string]$Text) {
    Write-Host ""
    Write-Host ("== " + $Text) -ForegroundColor Cyan
}

# Runs a program and captures what it prints, without PowerShell turning its messages into errors.
function Exec([scriptblock]$Command) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $output = & $Command 2>&1 | Out-String
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
    [pscustomobject]@{ Code = $code; Output = $output.Trim() }
}

function Wait-Url([string]$Url, [int]$Seconds, [string]$Name) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        try {
            $r = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 5
            if ($r.StatusCode -eq 200) { return }
        } catch { }
        Start-Sleep -Seconds 3
    }
    throw ($Name + " did not become ready within " + $Seconds + " seconds. Check it with: docker compose -f cicd\docker-compose.yml logs")
}

# Cleans up what was pasted: spaces, quotes, and a leading word such as "token" or "Bearer".
function Normalize-Token([string]$Value) {
    if (-not $Value) { return "" }
    $t = $Value.Trim().Trim('"').Trim("'")
    $t = $t -replace "(?i)^(token|bearer)\s+", ""
    return $t.Trim()
}

function Read-SecretToken {
    $secure = Read-Host "Paste the token here (nothing is shown as you type), then press Enter" -AsSecureString
    $plain = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure))
    return (Normalize-Token $plain)
}

# Says what was received WITHOUT showing it, so a wrong paste is easy to spot.
function Show-TokenInfo([string]$Value) {
    $kind = "a format I do not recognise (GitHub tokens start with github_pat_ or ghp_)"
    if ($Value -like "github_pat_*") { $kind = "a fine-grained token" }
    elseif ($Value -like "ghp_*") { $kind = "a classic token" }
    return ("Token received: " + $Value.Length + " characters, looks like " + $kind + ".")
}

# Asks GitHub whether the token works. Returns Ok, Status and a Message.
function Test-GitHubToken([string]$Value) {
    $headers = @{ Authorization = ("Bearer " + $Value); "User-Agent" = "finflow-cicd"; Accept = "application/vnd.github+json" }
    try {
        $repo = Invoke-RestMethod -Uri $apiUrl -Headers $headers
        return [pscustomobject]@{ Ok = $true; Status = 200; Message = ""; Repo = $repo }
    } catch {
        $status = 0
        if ($_.Exception.Response) { $status = [int]$_.Exception.Response.StatusCode }
        $message = "Could not reach GitHub: " + $_.Exception.Message
        if ($status -eq 401) { $message = "GitHub rejected this token (it is wrong, incomplete, expired or revoked)." }
        if ($status -eq 404) { $message = "GitHub says the repository was not found. Either https://github.com/guruscott-meyer/finflow does not exist, or this token was not given access to it." }
        return [pscustomobject]@{ Ok = $false; Status = $status; Message = $message; Repo = $null }
    }
}

Step "Checking Docker and Git"
foreach ($tool in @("docker", "git")) {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) { throw ($tool + " was not found. Install it first.") }
}
$check = Exec { docker info }
if ($check.Code -ne 0) { throw "Docker is not running. Start Docker Desktop and wait for it to say the engine is running." }

Step "Checking that your code is committed"
$dirty = Exec { git -C $root status --porcelain }
if ($dirty.Code -ne 0) { throw "This folder is not a Git repository. Run: git init; git branch -M main; git add -A; git commit -m 'first commit'" }
if ($dirty.Output) {
    throw "There are uncommitted changes. Jenkins and Argo CD only see committed code. Run: git add -A; git commit -m 'your message'"
}

Step "Checking your GitHub access token"
$token = $null
if ($GitHubToken) {
    $token = Normalize-Token $GitHubToken
} elseif (Test-Path $envFile) {
    $line = Get-Content $envFile | Where-Object { $_ -match "^GITHUB_TOKEN=.+" } | Select-Object -First 1
    if ($line) { $token = ($line -replace "^GITHUB_TOKEN=", "").Trim() }
}

$repo = $null
$attempts = 0
while (-not $repo) {
    if (-not $token) {
        if ($attempts -ge 3) {
            throw "Three tokens in a row did not work. Check the steps in docs\cicd.md (part 2), and test the token by hand as described under 'When something goes wrong'."
        }
        Write-Host "Jenkins and Argo CD need an access token for your GitHub repository (docs\cicd.md, part 2 shows how to create one)."
        $token = Read-SecretToken
        $attempts++
        if (-not $token) {
            Write-Host "Nothing was entered." -ForegroundColor Yellow
            continue
        }
    }
    Write-Host (Show-TokenInfo $token)
    $result = Test-GitHubToken $token
    if ($result.Ok) {
        $repo = $result.Repo
    } else {
        Write-Host $result.Message -ForegroundColor Yellow
        if ($result.Status -ne 401 -and $result.Status -ne 404) { throw $result.Message }
        $token = $null
    }
}
if ($repo.permissions -and -not $repo.permissions.push) {
    throw "The token can read the repository but not write to it. Jenkins has to push the new image version, so it needs permission 'Contents: Read and write' (docs\cicd.md, part 2)."
}
Set-Content -Path $envFile -Value @(("GITHUB_USER=" + $githubUser), ("GITHUB_TOKEN=" + $token)) -Encoding ascii
Write-Host ("Token accepted for " + $repo.full_name + " (saved in cicd\.env, which Git ignores).")

Step "Checking that GitHub has your latest code"
$localSha = (Exec { git -C $root rev-parse HEAD }).Output
$authUrl = "https://" + $githubUser + ":" + $token + "@github.com/guruscott-meyer/finflow.git"
$remoteLine = (Exec { git -C $root ls-remote $authUrl refs/heads/main }).Output
$remoteSha = ""
if ($remoteLine -match "^([0-9a-f]{40})") { $remoteSha = $Matches[1] }
if (-not $remoteSha) {
    throw "GitHub has no 'main' branch yet. Push your code first:  git remote add origin https://github.com/guruscott-meyer/finflow.git  (if you have not),  git branch -M main,  git push -u origin main"
}
if ($remoteSha -ne $localSha) {
    $known = Exec { git -C $root cat-file -e ($remoteSha + "^{commit}") }
    if ($known.Code -ne 0) {
        throw "GitHub has commits you do not have (for example the deployment commits Jenkins makes). Run:  git pull --rebase origin main"
    }
    $ahead = Exec { git -C $root merge-base --is-ancestor $remoteSha $localSha }
    if ($ahead.Code -eq 0) {
        throw "You have commits GitHub does not have yet. Jenkins and Argo CD only see what is on GitHub. Run:  git push origin main"
    }
    throw "Your branch and GitHub's main have diverged. Run:  git pull --rebase origin main  and then  git push origin main"
}
Write-Host ("GitHub main is at " + $localSha.Substring(0, 7) + ", the same as your code.")

Step "Preparing the cluster login for Jenkins"
# Jenkins uses this copy of your cluster login to check what Argo CD deployed. It is optional:
# without it, the pipeline still builds and publishes, and only skips the deployment check.
$haveCluster = $false
if (Get-Command kubectl -ErrorAction SilentlyContinue) {
    $ctx = (Exec { kubectl config current-context }).Output
    if ($ctx -eq "docker-desktop") {
        $view = Exec { kubectl config view --minify --flatten }
        $cluster = (Exec { kubectl config view --minify -o jsonpath="{.clusters[0].name}" }).Output
        $server = (Exec { kubectl config view --minify -o jsonpath="{.clusters[0].cluster.server}" }).Output
        if ($view.Code -eq 0 -and $cluster -and $server) {
            # The API is often on 127.0.0.1 with a random port (for example a kind cluster), and that address is not reachable from a container.
            # Use host.docker.internal with the same port; the host publishes it on 127.0.0.1.
            $uri = [System.Uri]$server
            $port = if ($uri.IsDefaultPort) { 6443 } else { $uri.Port }
            $containerServer = "https://host.docker.internal:" + $port
            Set-Content -Path $kubeconfigFile -Value $view.Output -Encoding ascii
            # Inside a container the cluster is reached by another name, whose certificate does not match.
            $null = Exec { kubectl --kubeconfig $kubeconfigFile config set-cluster $cluster --server=$containerServer --insecure-skip-tls-verify=true }
            $null = Exec { kubectl --kubeconfig $kubeconfigFile config unset ("clusters." + $cluster + ".certificate-authority-data") }
            $haveCluster = $true
        }
    }
}
if ($haveCluster) {
    Write-Host "Cluster login prepared (docker-desktop)."
} else {
    Set-Content -Path $kubeconfigFile -Value "" -Encoding ascii
    Write-Host "No Docker Desktop Kubernetes found. Jenkins will skip the deployment check. (Enable Kubernetes in Docker Desktop, then run this script again.)" -ForegroundColor Yellow
}

Step "Starting the registry"
docker compose --project-directory $cicd -f $composeFile up -d registry
if ($LASTEXITCODE -ne 0) { throw "docker compose failed (see above)." }

Step "Starting Jenkins (the first time it builds the image: a few minutes)"
docker compose --project-directory $cicd -f $composeFile up -d --build jenkins
if ($LASTEXITCODE -ne 0) { throw "docker compose failed (see above)." }
Wait-Url "http://localhost:8088/login" 300 "Jenkins"

Step "Ready"
Write-Host "  Jenkins   http://localhost:8088   user: finflow   password: finflow-dev"
Write-Host "  Registry  localhost:5001"
Write-Host "  Code      https://github.com/guruscott-meyer/finflow"
Write-Host ""
Write-Host "Jenkins checks GitHub every 2 minutes and starts a build by itself."
Write-Host "Next (after the first build, see docs\cicd.md): install Argo CD with   .\scripts\argocd-install.ps1"
