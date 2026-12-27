<#
.SYNOPSIS
    Replays a credit event already stored in Kafka to demonstrate consumer idempotency.

.DESCRIPTION
    Reads the original record (key|JSON) from the lumen.credit.events topic, re-publishes it unchanged
    (same eventId, same reference as Kafka key) with the Kafka console producer, then verifies how the
    two consumer groups reacted:

      - notifications stored for that eventId  : must stay 1 (notification-service deduplicates on event_id)
      - insight duplicateEventsIgnored counter : must grow by exactly 1
      - insight eventsProcessed                : must stay unchanged (the replay is not counted twice)
      - dashboard counters (total/pending/accepted/refused/processed) : must stay unchanged
      - timeline of the request still shows the event exactly once

    Pick the event with -Reference and/or -EventType, or -EventId directly. With no selector the script
    replays the most recent CREDIT_REQUEST_DECIDED event found on the topic.

    Use -DryRun to preview which record would be replayed without producing anything.

    Every real replay increments duplicateEventsIgnored by 1. Use scripts\stop-stack.ps1 -Reset and the
    demo scripts for a pristine state.

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\replay-credit-event.ps1

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\replay-credit-event.ps1 -Reference 'LB-CR-XXXXXX' -EventType DECIDED

.EXAMPLE
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts\replay-credit-event.ps1 -Reference 'LB-CR-XXXXXX' -EventType CREATED -DryRun
#>
param(
    [string]$Reference = '',
    [ValidateSet('', 'CREATED', 'DECIDED')]
    [string]$EventType = '',
    [string]$EventId = '',
    [switch]$DryRun,
    [string]$Gateway = 'http://localhost:8090',
    [string]$Keycloak = 'http://localhost:8180',
    [string]$Realm = 'lumenbank',
    [string]$ClientId = 'lumen-web',
    [string]$Topic = 'lumen.credit.events',
    [string]$KafkaContainer = 'lumen-kafka',
    [string]$PostgresContainer = 'lumen-postgres',
    [string]$PgUser = 'lumen',
    [string]$AdvisorUsername = 'nadia.advisor',
    [string]$AdvisorPassword = 'Nadia2026!'
)

$ErrorActionPreference = 'Stop'

function Invoke-Native {
    param([string]$FilePath, [string[]]$Arguments, [switch]$AllowFailure)
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = @(& $FilePath @Arguments 2>&1 | ForEach-Object { "$_" })
        $code = $LASTEXITCODE
    }
    finally {
        $ErrorActionPreference = $previous
    }
    if ($code -ne 0 -and -not $AllowFailure) {
        throw "$FilePath $($Arguments -join ' ') failed with exit code $code`: $($output -join ' | ')"
    }
    return [pscustomobject]@{ ExitCode = $code; Lines = $output }
}

function Invoke-Api {
    param([string]$Method = 'GET', [string]$Path, [string]$Token, [object]$Body)
    $headers = @{ Accept = 'application/json' }
    if ($Token) { $headers['Authorization'] = "Bearer $Token" }
    $params = @{ Method = $Method; Uri = "$Gateway$Path"; Headers = $headers; UseBasicParsing = $true; TimeoutSec = 30 }
    if ($null -ne $Body) {
        $params['ContentType'] = 'application/json'
        $params['Body'] = ($Body | ConvertTo-Json -Depth 6 -Compress)
    }
    try {
        $resp = Invoke-WebRequest @params
        $parsed = $null
        if ($resp.Content) { try { $parsed = $resp.Content | ConvertFrom-Json } catch { $parsed = $resp.Content } }
        return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $parsed }
    }
    catch {
        $r = $_.Exception.Response
        if ($null -eq $r) { return [pscustomobject]@{ Status = 0; Body = $null } }
        return [pscustomobject]@{ Status = [int]$r.StatusCode; Body = $null }
    }
}

function Get-AdvisorToken {
    $resp = Invoke-RestMethod -Method Post -Uri "$Keycloak/realms/$Realm/protocol/openid-connect/token" -Body @{
        grant_type = 'password'; client_id = $ClientId; username = $AdvisorUsername; password = $AdvisorPassword; scope = 'openid profile email'
    } -ContentType 'application/x-www-form-urlencoded'
    return $resp.access_token
}

function Get-SqlCount {
    param([string]$Database, [string]$Sql)
    $res = Invoke-Native -FilePath 'docker' -Arguments @('exec', $PostgresContainer, 'psql', '-U', $PgUser, '-d', $Database, '-t', '-A', '-c', $Sql)
    return (($res.Lines | Out-String).Trim())
}

if (-not $EventId -and -not $EventType -and -not $Reference) { $EventType = 'DECIDED' }

$token = Get-AdvisorToken
$statusBefore = (Invoke-Api -Path '/api/insights/status' -Token $token).Body
$dashBefore = (Invoke-Api -Path '/api/insights/dashboard' -Token $token).Body
if ($null -eq $statusBefore -or $null -eq $dashBefore) { throw 'Insight service is not reachable through the Gateway. Is the stack running?' }

Write-Host ''
Write-Host 'Lumen E-Bank - Kafka event replay' -ForegroundColor Cyan
Write-Host ("  selector        : reference='{0}' type='{1}' eventId='{2}'" -f $Reference, $EventType, $EventId)
Write-Host ("  before          : eventsProcessed={0} requestsProjected={1} duplicateEventsIgnored={2}" -f $statusBefore.eventsProcessed, $statusBefore.requestsProjected, $statusBefore.duplicateEventsIgnored)
Write-Host ("  dashboard before: total={0} pending={1} accepted={2} refused={3} processed={4}" -f $dashBefore.total, $dashBefore.pending, $dashBefore.accepted, $dashBefore.refused, $dashBefore.processed)

# 1. Read the topic from the beginning and find the original record.
$consumerArgs = @(
    'exec', $KafkaContainer, '/opt/kafka/bin/kafka-console-consumer.sh',
    '--bootstrap-server', 'localhost:9092', '--topic', $Topic,
    '--from-beginning', '--max-messages', '500', '--timeout-ms', '6000',
    '--property', 'print.key=true', '--property', 'key.separator=|'
)
$consume = Invoke-Native -FilePath 'docker' -Arguments $consumerArgs -AllowFailure
$records = @()
foreach ($line in $consume.Lines) {
    $sep = $line.IndexOf('|')
    if ($sep -le 0) { continue }
    $key = $line.Substring(0, $sep)
    $json = $line.Substring($sep + 1)
    try { $evt = $json | ConvertFrom-Json } catch { continue }
    if (-not $evt.eventId) { continue }
    $records += [pscustomobject]@{ Key = $key; Json = $json; Event = $evt }
}
Write-Host ("  topic           : read {0} record(s) from {1}" -f $records.Count, $Topic)

$candidates = @($records | Where-Object {
    ($EventId -eq '' -or $_.Event.eventId -eq $EventId) -and
    ($Reference -eq '' -or $_.Event.reference -eq $Reference) -and
    ($EventType -eq '' -or $_.Event.eventType -eq ("CREDIT_REQUEST_" + $EventType))
})
if ($candidates.Count -eq 0) {
    Write-Host '  [FAIL] No matching record found on the topic.' -ForegroundColor Red
    Write-Host '         Tip: run scripts\verify-kafka-resilience.ps1 or scripts\demo-flow.ps1 first, or check -Reference / -EventType.' -ForegroundColor DarkGray
    exit 1
}

# Prefer the most recently produced copy (last in partition order as listed) so replays of replays stay stable.
$chosen = $candidates | Select-Object -Last 1
$evt = $chosen.Event
$record = "{0}|{1}" -f $chosen.Key, $chosen.Json
Write-Host ''
Write-Host ("  record          : key={0}  eventType={1}  eventId={2}" -f $chosen.Key, $evt.eventType, $evt.eventId) -ForegroundColor Green
if ($evt.reference) { Write-Host ("                    reference={0}  channel={1}" -f $evt.reference, $evt.channel) }
if ($evt.decision) { Write-Host ("                    decision={0}  reason={1}" -f $evt.decision, $evt.reason) }
Write-Host ("  payload preview : " + $chosen.Json.Substring(0, [Math]::Min(150, $chosen.Json.Length)) + ' ...') -ForegroundColor DarkGray

if ($DryRun) {
    Write-Host ''
    Write-Host 'Dry run: nothing was produced. Remove -DryRun to replay this exact record.' -ForegroundColor Yellow
    exit 0
}

# 2. Produce the exact same record (same key, same JSON, same eventId) back to the topic.
$tmpFile = Join-Path ([IO.Path]::GetTempPath()) ("lumen-replay-" + [guid]::NewGuid().ToString('N') + '.txt')
[IO.File]::WriteAllText($tmpFile, $chosen.Key + '|' + $chosen.Json + "`n", (New-Object System.Text.UTF8Encoding($false)))
try {
    Invoke-Native -FilePath 'docker' -Arguments @('cp', $tmpFile, "${KafkaContainer}:/tmp/lumen-replay-manual.txt") | Out-Null
    $producerScript = "/opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 --topic $Topic --property parse.key=true --property key.separator='|' < /tmp/lumen-replay-manual.txt"
    $produce = Invoke-Native -FilePath 'docker' -Arguments @('exec', $KafkaContainer, 'sh', '-c', $producerScript)
    foreach ($line in $produce.Lines) { Write-Host "  producer        : $line" -ForegroundColor DarkGray }
}
finally {
    Remove-Item $tmpFile -Force -ErrorAction SilentlyContinue
}
Write-Host '  replayed        : identical record produced back to the topic (same key, same eventId)' -ForegroundColor DarkGray

# 3. Wait until the insight projection reports the duplicate.
$deadline = (Get-Date).AddSeconds(45)
$statusAfter = $null
while ((Get-Date) -lt $deadline) {
    $s = (Invoke-Api -Path '/api/insights/status' -Token $token).Body
    if ($null -ne $s -and $s.duplicateEventsIgnored -eq ($statusBefore.duplicateEventsIgnored + 1)) { $statusAfter = $s; break }
    Start-Sleep -Milliseconds 700
}
if ($null -eq $statusAfter) {
    Write-Host '  [FAIL] duplicateEventsIgnored did not increment within 45 s.' -ForegroundColor Red
    exit 1
}
Start-Sleep -Seconds 2
$dashAfter = (Invoke-Api -Path '/api/insights/dashboard' -Token $token).Body

# 4. Check both consumers and the read model.
$notifCount = Get-SqlCount 'notificationdb' ("SELECT count(*) FROM notifications WHERE event_id = '" + $evt.eventId + "';")
$expectedNotif = [int]$notifCount
$timeline = $null
if ($evt.reference) {
    $tl = (Invoke-Api -Path ("/api/insights/requests/" + $evt.reference + "/timeline") -Token $token)
    if ($tl.Status -eq 200) { $timeline = $tl.Body }
}

$checks = @()
$checks += [pscustomobject]@{ Ok = ($statusAfter.duplicateEventsIgnored -eq ($statusBefore.duplicateEventsIgnored + 1)); Text = ("duplicateEventsIgnored grew by exactly 1 ({0} -> {1})" -f $statusBefore.duplicateEventsIgnored, $statusAfter.duplicateEventsIgnored) }
$checks += [pscustomobject]@{ Ok = ($statusAfter.eventsProcessed -eq $statusBefore.eventsProcessed); Text = ("eventsProcessed unchanged ({0}) - the replay was not applied twice" -f $statusAfter.eventsProcessed) }
$checks += [pscustomobject]@{ Ok = ($statusAfter.requestsProjected -eq $statusBefore.requestsProjected); Text = ("requestsProjected unchanged ({0})" -f $statusAfter.requestsProjected) }
$checks += [pscustomobject]@{ Ok = ($dashAfter.total -eq $dashBefore.total -and $dashAfter.pending -eq $dashBefore.pending -and $dashAfter.accepted -eq $dashBefore.accepted -and $dashAfter.refused -eq $dashBefore.refused -and $dashAfter.processed -eq $dashBefore.processed); Text = ("dashboard counters unchanged (total={0} pending={1} accepted={2} refused={3} processed={4})" -f $dashAfter.total, $dashAfter.pending, $dashAfter.accepted, $dashAfter.refused, $dashAfter.processed) }
if ($evt.eventType -eq 'CREDIT_REQUEST_DECIDED') {
    $checks += [pscustomobject]@{ Ok = ($expectedNotif -eq 1); Text = ("notificationdb still holds exactly 1 notification for eventId {0} (count={1})" -f $evt.eventId, $expectedNotif) }
}
else {
    $checks += [pscustomobject]@{ Ok = ($expectedNotif -eq 0); Text = ("notificationdb holds 0 notifications for creation eventId {0} (creation events never notify clients)" -f $evt.eventId) }
}
if ($null -ne $timeline) {
    $sameEvent = @($timeline.events | Where-Object { $_.eventId -eq $evt.eventId }).Count
    $checks += [pscustomobject]@{ Ok = ($sameEvent -eq 1); Text = ("timeline of {0} contains event {1} exactly once ({2} event(s) in total)" -f $evt.reference, $evt.eventId, @($timeline.events).Count) }
}

Write-Host ''
$failed = 0
foreach ($c in $checks) {
    if ($c.Ok) { Write-Host ("  [PASS] " + $c.Text) -ForegroundColor Green }
    else { $failed++; Write-Host ("  [FAIL] " + $c.Text) -ForegroundColor Red }
}
Write-Host ("  after           : eventsProcessed={0} requestsProjected={1} duplicateEventsIgnored={2}" -f $statusAfter.eventsProcessed, $statusAfter.requestsProjected, $statusAfter.duplicateEventsIgnored)
Write-Host ''
if ($failed -gt 0) {
    Write-Host ("REPLAY CHECK FAILED - {0} assertion(s) did not hold." -f $failed) -ForegroundColor Red
    exit 1
}
Write-Host ("REPLAY OK - duplicate ignored by both consumer groups, no notification or metric changed.") -ForegroundColor Green
exit 0
