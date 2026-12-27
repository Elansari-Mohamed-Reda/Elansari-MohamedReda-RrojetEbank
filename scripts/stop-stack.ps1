<#
.SYNOPSIS
    Stops the Lumen E-Bank Docker Compose stack.

.DESCRIPTION
    Default: `docker compose down` - stops and removes the containers and the lumen-net network while
    KEEPING the lumen-postgres-data and lumen-kafka-data volumes, so the next start resumes with the
    same requests, notifications, projection and Kafka offsets.

    -Reset: `docker compose down -v --remove-orphans` - also deletes both volumes so the next start is
    a clean first boot (empty databases, empty Kafka topic, fresh Keycloak realm import).

    Images stay cached either way. Use scripts\start-stack.ps1 to start again.

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\stop-stack.ps1

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\stop-stack.ps1 -Reset
#>
param(
    [switch]$Reset,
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

if ($Reset) {
    Write-Host 'Stopping Lumen E-Bank and DELETING data volumes (clean first boot next time) ...' -ForegroundColor Yellow
    $composeArgs = @('compose', '-f', $ComposeFile, 'down', '-v', '--remove-orphans')
}
else {
    Write-Host 'Stopping Lumen E-Bank (data volumes are kept) ...' -ForegroundColor Cyan
    $composeArgs = @('compose', '-f', $ComposeFile, 'down')
}

$res = Invoke-Native -FilePath 'docker' -Arguments $composeArgs
foreach ($line in $res.Lines) {
    if ($line.Trim()) { Write-Host "  $($line.Trim())" -ForegroundColor DarkGray }
}
if ($res.ExitCode -ne 0) {
    throw "docker $($composeArgs -join ' ') failed with exit code $($res.ExitCode)"
}

if ($Reset) {
    Write-Host 'Stack stopped and volumes lumen-postgres-data / lumen-kafka-data removed.' -ForegroundColor Green
}
else {
    Write-Host 'Stack stopped. Data volumes kept (use -Reset to wipe them).' -ForegroundColor Green
}
