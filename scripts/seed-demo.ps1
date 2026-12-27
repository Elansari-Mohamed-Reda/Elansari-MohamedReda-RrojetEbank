<#
.SYNOPSIS
    Seeds the documented end-to-end demo scenario (delegates to demo-flow.ps1).

.DESCRIPTION
    Convenience wrapper around scripts\demo-flow.ps1. It runs the full required scenario against the
    running stack and writes evidence under docs/evidence/:

      - demo-flow-output.txt      (human-readable PASS/FAIL transcript, 100 assertions)
      - demo-refs.json            (machine-readable references / eventIds / notification ids)
      - telegram-transcript.json  (Telegram Sandbox transcript used by screenshots)

    The demo is re-runnable because assertions are expressed as deltas against the starting state.
    Use -SkipSeed to skip the optional Part 6 data (seeded requests used by the screenshots).
    For a pristine first-boot state, reset the stack first: scripts\reset-stack.ps1

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\seed-demo.ps1

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\seed-demo.ps1 -SkipSeed
#>
param(
    [switch]$SkipSeed,
    [string]$Gateway = 'http://localhost:8090',
    [string]$Keycloak = 'http://localhost:8180'
)

$ErrorActionPreference = 'Stop'

$demo = Join-Path $PSScriptRoot 'demo-flow.ps1'
if (-not (Test-Path $demo)) { throw "demo-flow.ps1 not found at $demo" }

$args = @{}
if ($SkipSeed) { $args['SkipSeed'] = $true }
if ($Gateway) { $args['Gateway'] = $Gateway }
if ($Keycloak) { $args['Keycloak'] = $Keycloak }

& $demo @args
exit $LASTEXITCODE
