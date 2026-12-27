<# 
.SYNOPSIS
    Resets the Lumen E-Bank stack to a clean first boot.

.DESCRIPTION
    Convenience wrapper that:
      1. stops the stack and deletes the Docker volumes (lumen-postgres-data, lumen-kafka-data)
      2. starts the stack again with docker compose up -d --wait
      3. waits until the API Gateway routes are warm (Eureka registration can take ~60 s)

    Equivalent to:
      scripts\stop-stack.ps1 -Reset
      scripts\start-stack.ps1

    After a reset you typically run:
      scripts\demo-flow.ps1
      scripts\verify-kafka-resilience.ps1

.NOTES
    Requires Windows PowerShell 5.1+ or PowerShell 7+, Docker Desktop / Docker Engine and Docker Compose v2.
#>
param(
    [int]$TimeoutSeconds = 420,
    [int]$GatewayWarmupSeconds = 150,
    [string]$Gateway = 'http://localhost:8090'
)

$ErrorActionPreference = 'Stop'

$stop = Join-Path $PSScriptRoot 'stop-stack.ps1'
$start = Join-Path $PSScriptRoot 'start-stack.ps1'

& $stop -Reset
if ($LASTEXITCODE -ne 0) { throw "stop-stack.ps1 failed with exit code $LASTEXITCODE" }

& $start -TimeoutSeconds $TimeoutSeconds -GatewayWarmupSeconds $GatewayWarmupSeconds -Gateway $Gateway
if ($LASTEXITCODE -ne 0) { throw "start-stack.ps1 failed with exit code $LASTEXITCODE" }

Write-Host ''
Write-Host 'Reset complete. The stack is clean (fresh databases, fresh Kafka topic, fresh Keycloak import).' -ForegroundColor Green
Write-Host 'Run scripts\demo-flow.ps1 to reproduce the documented demo state.' -ForegroundColor DarkGray
