<#
.SYNOPSIS
    Starts the Lumen E-Bank Docker Compose stack and waits until the API Gateway is routing traffic.

.DESCRIPTION
    Runs `docker compose up -d --wait`, then polls the Gateway until:
      - GET /api/bot/info returns 200 (bot service registered and reachable), and
      - GET /api/credit/requests returns 401 anonymously (credit route up and protected).

    A fresh boot can answer 503 for up to ~60 s while Eureka registrations and the Gateway route
    cache warm up; this script hides that delay.

.NOTES
    Requires Windows PowerShell 5.1+ or PowerShell 7+, Docker Desktop / Docker Engine and Docker Compose v2.
#>
param(
    [int]$TimeoutSeconds = 420,
    [int]$GatewayWarmupSeconds = 150,
    [string]$Gateway = 'http://localhost:8090',
    [string]$ComposeFile = (Resolve-Path (Join-Path $PSScriptRoot '..\docker-compose.yml')).Path
)

$ErrorActionPreference = 'Stop'

function Invoke-Native {
    param([string]$FilePath, [string[]]$Arguments)
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = @(& $FilePath @Arguments 2>&1 | ForEach-Object { "$_" })
        $code = $LASTEXITCODE
    }
    finally {
        $ErrorActionPreference = $previous
    }
    return [pscustomobject]@{ ExitCode = $code; Lines = $output }
}

Write-Host 'Starting Lumen E-Bank with Docker Compose (this builds images on first run) ...' -ForegroundColor Cyan
$up = Invoke-Native -FilePath 'docker' -Arguments @('compose', '-f', $ComposeFile, 'up', '-d', '--wait', '--wait-timeout', "$TimeoutSeconds")
foreach ($line in ($up.Lines | Select-Object -Last 16)) {
    if ($line.Trim()) { Write-Host "  $line" -ForegroundColor DarkGray }
}
if ($up.ExitCode -ne 0) {
    throw "docker compose up failed with exit code $($up.ExitCode). Inspect with: docker compose logs"
}

Write-Host 'Waiting for Eureka registrations and Gateway routes (can take up to ~60 s on a fresh boot) ...' -ForegroundColor Cyan
$deadline = (Get-Date).AddSeconds($GatewayWarmupSeconds)
$warm = $false
$lastState = 'no response yet'
while ((Get-Date) -lt $deadline) {
    $botStatus = 0
    try {
        $info = Invoke-WebRequest -Uri "$Gateway/api/bot/info" -UseBasicParsing -TimeoutSec 5
        $botStatus = [int]$info.StatusCode
    }
    catch { $botStatus = 0 }

    $creditStatus = 0
    try {
        $probe = Invoke-WebRequest -Uri "$Gateway/api/credit/requests" -UseBasicParsing -TimeoutSec 5
        $creditStatus = [int]$probe.StatusCode
    }
    catch {
        $r = $_.Exception.Response
        if ($null -ne $r) { $creditStatus = [int]$r.StatusCode }
    }

    $lastState = "GET /api/bot/info -> $botStatus, anonymous GET /api/credit/requests -> $creditStatus"
    if ($botStatus -eq 200 -and $creditStatus -eq 401) { $warm = $true; break }
    Start-Sleep -Seconds 3
}
if (-not $warm) {
    throw "Gateway routes did not become ready within $GatewayWarmupSeconds s ($lastState). Try: docker compose logs gateway-service"
}

Write-Host ''
Write-Host 'Lumen E-Bank is ready.' -ForegroundColor Green
Write-Host ("  Portal           : http://localhost:4200")
Write-Host ("  API Gateway      : {0}   (anonymous /api/credit/requests -> 401)" -f $Gateway)
Write-Host ("  Keycloak         : http://localhost:8180   (admin / admin)")
Write-Host ("  Eureka dashboard : http://localhost:8761")
Write-Host ("  Kafka (host)     : localhost:9092   topic lumen.credit.events")
Write-Host ("  Postgres (host)  : localhost:5433   databases creditdb, notificationdb, insightdb, keycloakdb")
Write-Host ''
Write-Host 'Next: powershell -NoProfile -ExecutionPolicy Bypass -File scripts\demo-flow.ps1' -ForegroundColor DarkGray
