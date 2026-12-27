<#
.SYNOPSIS
    Alias for replay-credit-event.ps1.

.DESCRIPTION
    Replays an original credit event from the Kafka topic to demonstrate consumer idempotency.
    This wrapper forwards all arguments to scripts\replay-credit-event.ps1, which:
      - finds the original record (key + JSON) in lumen.credit.events
      - re-publishes it unchanged (same eventId, same reference key)
      - proves notification dedupe (count stays 1) and insight duplicate detection (counter +1)

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\replay-event.ps1

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\replay-event.ps1 -Reference LB-CR-XXXXXX -EventType DECIDED -DryRun
#>
[CmdletBinding()]
param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [object[]]$ForwardArgs
)

$ErrorActionPreference = 'Stop'
$target = Join-Path $PSScriptRoot 'replay-credit-event.ps1'
if (-not (Test-Path $target)) { throw "replay-credit-event.ps1 not found at $target" }

& $target @ForwardArgs
exit $LASTEXITCODE
