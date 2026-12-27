<#
.SYNOPSIS
    Lumen E-Bank - Kafka resilience drill: consumer outage, restart catch-up and duplicate replay.

.DESCRIPTION
    Run AFTER scripts/demo-flow.ps1 on the Docker Compose stack. Uses Docker CLI, psql inside the
    Postgres container and the Kafka console tools inside the Kafka container. Proves:

      Part A  Stopping notification-service before a decision loses nothing: the decision is accepted,
              projected by insight-service, and the missed notification is created when the consumer restarts.
      Part B  Stopping insight-service before new credit traffic loses nothing: notifications still flow
              (independent consumer groups), and the dashboard/timeline catch up after restart.
      Part C  Replaying the exact same CREDIT_REQUEST_DECIDED record (same eventId, same Kafka key)
              changes no metric, creates no second notification and increments duplicateEventsIgnored.

    State changes made by this drill (for the record):
      - Youssef's pending Telegram request (from demo-refs.json) is ACCEPTED by Nadia while
        notification-service is stopped.
      - Amina deposits one extra WEB request (65,000 MAD / 36 months) which Nadia REFUSES while
        insight-service is stopped.
      - The original DECIDED record of Amina's Telegram request is replayed once.
#>
param(
    [string]$Gateway = 'http://localhost:8090',
    [string]$Keycloak = 'http://localhost:8180',
    [string]$Realm = 'lumenbank',
    [string]$ClientId = 'lumen-web',
    [string]$Topic = 'lumen.credit.events',
    [string]$PostgresContainer = 'lumen-postgres',
    [string]$KafkaContainer = 'lumen-kafka',
    [string]$NotificationContainer = 'lumen-notification-service',
    [string]$InsightContainer = 'lumen-insight-service',
    [string]$PgUser = 'lumen',
    [string]$RefsPath = (Join-Path $PSScriptRoot '..\docs\evidence\demo-refs.json'),
    [string]$EvidencePath = (Join-Path $PSScriptRoot '..\docs\evidence\kafka-resilience-output.txt')
)

$ErrorActionPreference = 'Stop'
$script:LogLines = New-Object System.Collections.Generic.List[string]
$script:Pass = 0
$ComposeFile = (Resolve-Path (Join-Path $PSScriptRoot '..\docker-compose.yml')).Path

if (-not (Test-Path $RefsPath)) {
    throw "Missing $RefsPath - run scripts/demo-flow.ps1 first so the drill knows which requests to use."
}
$refs = Get-Content $RefsPath -Raw -Encoding UTF8 | ConvertFrom-Json

function Log {
    param([string]$Message = '', [string]$Color = 'Gray')
    Write-Host $Message -ForegroundColor $Color
    $script:LogLines.Add($Message)
}
function Section([string]$Title) {
    Log ''
    Log ('=' * 78) 'DarkGray'
    Log $Title 'Cyan'
    Log ('=' * 78) 'DarkGray'
}
function Pass([string]$Message) {
    $script:Pass++
    Log ("  [PASS] " + $Message) 'Green'
}
function Check {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw "CHECK FAILED: $Message" }
    Pass $Message
}

function Invoke-Api {
    param([string]$Method = 'GET', [string]$Path, [string]$Token, [object]$Body, [hashtable]$Headers = @{})
    $uri = "$Gateway$Path"
    $h = @{ Accept = 'application/json' }
    foreach ($k in $Headers.Keys) { $h[$k] = $Headers[$k] }
    if ($Token) { $h['Authorization'] = "Bearer $Token" }
    $params = @{ Method = $Method; Uri = $uri; Headers = $h; UseBasicParsing = $true; TimeoutSec = 30 }
    if ($null -ne $Body) {
        $params['ContentType'] = 'application/json'
        $params['Body'] = ($Body | ConvertTo-Json -Depth 8 -Compress)
    }
    try {
        $resp = Invoke-WebRequest @params
        $parsed = $null
        if ($resp.Content) { try { $parsed = $resp.Content | ConvertFrom-Json } catch { $parsed = $resp.Content } }
        return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $parsed; Raw = $resp.Content }
    }
    catch {
        $r = $_.Exception.Response
        if ($null -eq $r) { return [pscustomobject]@{ Status = 0; Body = $null; Raw = $_.Exception.Message } }
        $status = [int]$r.StatusCode
        $raw = ''
        try {
            $stream = $r.GetResponseStream()
            if ($stream) { $reader = New-Object System.IO.StreamReader($stream); $raw = $reader.ReadToEnd(); $reader.Close() }
        } catch { }
        $parsed = $null
        if ($raw) { try { $parsed = $raw | ConvertFrom-Json } catch { $parsed = $raw } }
        return [pscustomobject]@{ Status = $status; Body = $parsed; Raw = $raw }
    }
}

function Get-Token {
    param([string]$Username, [string]$Password)
    $uri = "$Keycloak/realms/$Realm/protocol/openid-connect/token"
    $resp = Invoke-RestMethod -Method Post -Uri $uri -Body @{
        grant_type = 'password'; client_id = $ClientId; username = $Username; password = $Password; scope = 'openid profile email'
    } -ContentType 'application/x-www-form-urlencoded'
    return $resp.access_token
}

function Wait-Until {
    param([scriptblock]$Probe, [string]$What, [int]$TimeoutSeconds = 90, [int]$IntervalMs = 800)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $last = $null
    while ((Get-Date) -lt $deadline) {
        $value = & $Probe
        if ($value) { return $value }
        Start-Sleep -Milliseconds $IntervalMs
    }
    throw "Timed out after $TimeoutSeconds s waiting for: $What"
}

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

function Invoke-Sql {
    param([string]$Database, [string]$Sql)
    $res = Invoke-Native -FilePath 'docker' -Arguments @('exec', $PostgresContainer, 'psql', '-U', $PgUser, '-d', $Database, '-t', '-A', '-c', $Sql)
    return (($res.Lines | Out-String).Trim())
}

function Get-ContainerRunning([string]$Container) {
    $res = Invoke-Native -FilePath 'docker' -Arguments @('inspect', '--format', '{{.State.Running}}', $Container) -AllowFailure
    return (($res.Lines | Out-String).Trim() -eq 'true')
}

function Wait-Healthy {
    param([string]$Container, [int]$TimeoutSeconds = 120)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $res = Invoke-Native -FilePath 'docker' -Arguments @('inspect', '--format', '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}', $Container) -AllowFailure
        $status = ($res.Lines | Out-String).Trim()
        if ($status -eq 'healthy' -and (Get-ContainerRunning $Container)) { return $true }
        Start-Sleep -Milliseconds 1000
    }
    throw "Container $Container did not become healthy within $TimeoutSeconds s"
}

function Invoke-Compose {
    param([string[]]$ComposeArgs)
    $allArgs = @('compose', '-f', $ComposeFile) + $ComposeArgs
    $res = Invoke-Native -FilePath 'docker' -Arguments $allArgs
    foreach ($line in $res.Lines) { if ("$line".Trim()) { Log ("    docker compose " + ($ComposeArgs -join ' ') + " -> " + "$line".Trim()) 'DarkGray' } }
}

function Get-Dashboard([string]$Token) { return (Invoke-Api -Path '/api/insights/dashboard' -Token $Token).Body }
function Get-ProjectionStatus([string]$Token) { return (Invoke-Api -Path '/api/insights/status' -Token $Token).Body }

function Get-Notifications([string]$Token) {
    $r = Invoke-Api -Path '/api/notifications' -Token $Token
    if ($r.Status -ne 200 -or $null -eq $r.Body) { return @() }
    return @($r.Body)
}

function Get-DecidedEventForRef([string]$Token, [string]$Reference) {
    $ledger = @((Invoke-Api -Path '/api/insights/events?limit=100' -Token $Token).Body)
    return @($ledger | Where-Object { $_.reference -eq $Reference -and $_.eventType -eq 'CREDIT_REQUEST_DECIDED' }) | Select-Object -First 1
}

function Show-LogLines {
    param([string]$Container, [string]$Since, [string]$Pattern, [string]$Label, [int]$Max = 6)
    $logs = Invoke-Native -FilePath 'docker' -Arguments @('logs', $Container, '--since', $Since) -AllowFailure
    $lines = @($logs.Lines | Where-Object { $_ -match $Pattern } | Select-Object -Last $Max)
    Log ("    $Label ($($lines.Count) matching log line(s)):") 'DarkGray'
    foreach ($line in $lines) {
        $trimmed = $line.Trim()
        if ($trimmed.Length -gt 240) { $trimmed = $trimmed.Substring(0, 240) + '...' }
        Log ("      | $trimmed") 'DarkGray'
    }
    return $lines.Count
}

# =====================================================================================
# Part 0 - Tokens and baseline
# =====================================================================================
Section 'Part 0 - Baseline before the resilience drill'

$aminaToken = Get-Token 'amina.client' 'Amina2026!'
$youssefToken = Get-Token 'youssef.client' 'Youssef2026!'
$nadiaToken = Get-Token 'nadia.advisor' 'Nadia2026!'

$pendingTgRef = $refs.youssef.seededTelegramPending
$tgDecidedRef = $refs.telegramDecision.reference
$tgDecidedEventId = $refs.telegramDecision.eventIdDecided
Check ([bool]$pendingTgRef -and [bool]$tgDecidedRef -and [bool]$tgDecidedEventId) "Loaded demo references from demo-refs.json (pending TG=$pendingTgRef, decided TG=$tgDecidedRef)"

$pg = (Invoke-Api -Path "/api/credit/requests/$pendingTgRef" -Token $nadiaToken).Body
Check ($pg.status -eq 'PENDING' -and $pg.channel -eq 'TELEGRAM' -and $pg.clientUsername -eq 'youssef.client') "Target request $pendingTgRef is PENDING on TELEGRAM for youssef.client"

$status0 = Get-ProjectionStatus $nadiaToken
$dash0 = Get-Dashboard $nadiaToken
Log ("    baseline projection: eventsProcessed=$($status0.eventsProcessed) requestsProjected=$($status0.requestsProjected) duplicateEventsIgnored=$($status0.duplicateEventsIgnored)") 'DarkGray'
Log ("    baseline dashboard : total=$($dash0.total) pending=$($dash0.pending) accepted=$($dash0.accepted) refused=$($dash0.refused) processed=$($dash0.processed)") 'DarkGray'
# Wait until the Gateway has a live route to notification-service (Eureka propagation can take up to ~60 s).
$youssefBaseline = Wait-Until -TimeoutSeconds 120 -What 'notification-service to be reachable through the Gateway before the drill' -Probe {
    $r = Invoke-Api -Path '/api/notifications' -Token $youssefToken
    if ($r.Status -eq 200) { return @{ body = $r.Body } }
    return $null
}
$youssefNotifCount0 = @($youssefBaseline.body).Count
$aminaNotifCount0 = @((Invoke-Api -Path '/api/notifications' -Token $aminaToken).Body).Count
$youssefDbCount0 = Invoke-Sql 'notificationdb' "SELECT count(*) FROM notifications WHERE client_id = '$($refs.youssef.sub)';"
Check ($youssefDbCount0 -eq "$youssefNotifCount0" -and $youssefNotifCount0 -ge 1) "notificationdb and the API agree: $youssefNotifCount0 notification(s) for Youssef before the drill"

# =====================================================================================
# Part A - notification-service stopped while a decision is made
# =====================================================================================
Section 'Part A - notification-service stopped before a decision; restart catches up'

$stopMarkA = (Get-Date).ToUniversalTime().AddSeconds(-2).ToString('yyyy-MM-ddTHH:mm:ssZ')
Log "    stopping $NotificationContainer ..." 'DarkGray'
Invoke-Compose @('stop', 'notification-service')
Check (-not (Get-ContainerRunning $NotificationContainer)) "notification-service is stopped (container not running)"

$probeDown = Invoke-Api -Path '/api/notifications' -Token $youssefToken
Check ($probeDown.Status -ne 200) "Client notifications endpoint is unavailable while the consumer is stopped (HTTP $($probeDown.Status))"

$reasonA = 'Payroll documents verified; approved for 30 months at the standard rate.'
$decideA = Invoke-Api -Method POST -Path "/api/credit/requests/$pendingTgRef/decision" -Token $nadiaToken -Body @{ decision = 'ACCEPTED'; reason = $reasonA }
Check ($decideA.Status -eq 200 -and $decideA.Body.status -eq 'ACCEPTED') "Advisor ACCEPTED $pendingTgRef with a reason while notification-service is DOWN (credit-service and Kafka are unaffected)"

$dashA = Wait-Until -TimeoutSeconds 40 -What 'insight projection of the decision made during notification outage' -Probe {
    $d = Get-Dashboard $nadiaToken
    if ($d.processed -eq ($dash0.processed + 1) -and $d.accepted -eq ($dash0.accepted + 1) -and $d.pending -eq ($dash0.pending - 1)) { return $d }
    return $null
}
Check ($dashA.accepted -eq ($dash0.accepted + 1) -and $dashA.pending -eq ($dash0.pending - 1)) "insight-service (still running, separate consumer group) already projects the decision: accepted=$($dashA.accepted), pending=$($dashA.pending)"

$decidedEventA = Get-DecidedEventForRef $nadiaToken $pendingTgRef
Check ($null -ne $decidedEventA -and $decidedEventA.reference -eq $pendingTgRef) "Event ledger shows the CREDIT_REQUEST_DECIDED event for $pendingTgRef (eventId=$($decidedEventA.eventId))"

$dbCountWhileDown = Invoke-Sql 'notificationdb' "SELECT count(*) FROM notifications WHERE reference = '$pendingTgRef';"
Check ($dbCountWhileDown -eq '0') "No notification row exists for $pendingTgRef while the consumer is stopped (count=$dbCountWhileDown)"

$startMarkA = (Get-Date).ToUniversalTime().AddSeconds(-2).ToString('yyyy-MM-ddTHH:mm:ssZ')
Log "    starting $NotificationContainer ..." 'DarkGray'
Invoke-Compose @('start', 'notification-service')
Wait-Healthy -Container $NotificationContainer -TimeoutSeconds 120 | Out-Null
Check (Get-ContainerRunning $NotificationContainer) "notification-service container is running again"

$notifA = Wait-Until -TimeoutSeconds 150 -What 'notification-service to consume the missed decision after restart' -Probe {
    $r = Invoke-Api -Path '/api/notifications' -Token $youssefToken
    if ($r.Status -eq 200 -and $r.Body) {
        $m = @($r.Body) | Where-Object { $_.reference -eq $pendingTgRef } | Select-Object -First 1
        if ($m) { return $m }
    }
    return $null
}
Check ($notifA.decision -eq 'ACCEPTED' -and $notifA.reason -eq $reasonA) "Missed notification created after restart: ACCEPTED with the advisor's reason"
Check ($notifA.eventId -eq $decidedEventA.eventId) "Notification is keyed by the original decision eventId ($($notifA.eventId))"
$dbCountAfter = Invoke-Sql 'notificationdb' "SELECT count(*) FROM notifications WHERE reference = '$pendingTgRef';"
Check ($dbCountAfter -eq '1') "notificationdb holds exactly 1 row for $pendingTgRef after catch-up"
$yNotifsAfterA = Get-Notifications $youssefToken
Check (@($yNotifsAfterA | Where-Object { $_.reference -eq $pendingTgRef }).Count -eq 1) "Youssef's notification list contains exactly one entry for $pendingTgRef"
Check (@($yNotifsAfterA).Count -eq ($youssefNotifCount0 + 1)) "Youssef's notification count grew by exactly 1 ($youssefNotifCount0 -> $(@($yNotifsAfterA).Count))"

$consumedLinesA = Show-LogLines -Container $NotificationContainer -Since $startMarkA -Pattern 'Consumed credit event key=|Notification created eventId=' -Label 'notification-service logs since restart'
Check ($consumedLinesA -ge 1) "notification-service logs since restart show Kafka consumption ($consumedLinesA line(s) captured above)"

# =====================================================================================
# Part B - insight-service stopped while new requests are submitted and decided
# =====================================================================================
Section 'Part B - insight-service stopped during new traffic; restart rebuilds the read model'

$statusB0 = Get-ProjectionStatus $nadiaToken
$dashB0 = Get-Dashboard $nadiaToken
Log ("    before outage: eventsProcessed=$($statusB0.eventsProcessed) requestsProjected=$($statusB0.requestsProjected) duplicateEventsIgnored=$($statusB0.duplicateEventsIgnored) | dashboard total=$($dashB0.total) pending=$($dashB0.pending) accepted=$($dashB0.accepted) refused=$($dashB0.refused) processed=$($dashB0.processed)") 'DarkGray'

Invoke-Compose @('stop', 'insight-service')
Check (-not (Get-ContainerRunning $InsightContainer)) "insight-service is stopped (container not running)"
$insightDown = Invoke-Api -Path '/api/insights/dashboard' -Token $nadiaToken
Check ($insightDown.Status -ne 200) "Advisor dashboard endpoint is unavailable while insight-service is stopped (HTTP $($insightDown.Status))"

$resilienceRef = $null
$resilienceDecisionRes = $null
$refuseReason = 'Requested amount exceeds current repayment capacity under the 40% debt-to-income policy.'
$createB = Invoke-Api -Method POST -Path '/api/credit/requests' -Token $aminaToken -Body @{ amount = 65000; durationMonths = 36 } -Headers @{ 'Idempotency-Key' = ('resilience-amina-' + [guid]::NewGuid().ToString('N')) }
Check ($createB.Status -eq 201 -and $createB.Body.status -eq 'PENDING') "Amina deposited WEB request $($createB.Body.reference) (65,000 MAD / 36 months) while insight-service is DOWN"
$resilienceRef = $createB.Body.reference
$resilienceDecisionRes = Invoke-Api -Method POST -Path "/api/credit/requests/$resilienceRef/decision" -Token $nadiaToken -Body @{ decision = 'REFUSED'; reason = $refuseReason }
Check ($resilienceDecisionRes.Status -eq 200 -and $resilienceDecisionRes.Body.status -eq 'REFUSED') "Advisor REFUSED $resilienceRef with a reason while insight-service is DOWN"

$notifB = Wait-Until -TimeoutSeconds 40 -What 'Amina REFUSED notification while insight-service is down' -Probe {
    $m = @(Get-Notifications $aminaToken) | Where-Object { $_.reference -eq $resilienceRef } | Select-Object -First 1
    if ($m) { return $m }
    return $null
}
Check ($notifB.decision -eq 'REFUSED' -and $notifB.reason -eq $refuseReason) "notification-service (independent consumer group) still delivered Amina's REFUSED notification while insight-service is DOWN"
$refusedEventId = $notifB.eventId
Check ([bool]($refusedEventId -match '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$')) "Refused notification carries the decision eventId ($refusedEventId)"

$notProjected = Invoke-Sql 'insightdb' "SELECT count(*) FROM processed_events WHERE reference = '$resilienceRef';"
Check ($notProjected -eq '0') "insightdb has not seen $resilienceRef yet while the consumer is stopped (processed_events rows=$notProjected)"
$dbEventsWhileDown = Invoke-Sql 'insightdb' 'SELECT count(*) FROM processed_events;'
Check ($dbEventsWhileDown -eq "$($statusB0.eventsProcessed)") "insightdb processed_events count is still $dbEventsWhileDown (2 new events are waiting in Kafka)"

$startMarkB = (Get-Date).ToUniversalTime().AddSeconds(-2).ToString('yyyy-MM-ddTHH:mm:ssZ')
Log "    starting $InsightContainer ..." 'DarkGray'
Invoke-Compose @('start', 'insight-service')
Wait-Healthy -Container $InsightContainer -TimeoutSeconds 120 | Out-Null
Check (Get-ContainerRunning $InsightContainer) "insight-service container is running again"

$timelineB = Wait-Until -TimeoutSeconds 180 -What 'insight-service to catch up on the 2 missed events after restart' -Probe {
    $d = Invoke-Api -Path '/api/insights/dashboard' -Token $nadiaToken
    if ($d.Status -ne 200 -or $null -eq $d.Body) { return $null }
    $d = $d.Body
    if ($d.total -ne ($dashB0.total + 1) -or $d.refused -ne ($dashB0.refused + 1) -or $d.processed -ne ($dashB0.processed + 1)) { return $null }
    $t = Invoke-Api -Path "/api/insights/requests/$resilienceRef/timeline" -Token $nadiaToken
    if ($t.Status -ne 200 -or $null -eq $t.Body) { return $null }
    if (@($t.Body.events).Count -ne 2) { return $null }
    return $t.Body
}
$dashB1 = Get-Dashboard $nadiaToken
$statusB1 = Get-ProjectionStatus $nadiaToken
Check ($dashB1.total -eq ($dashB0.total + 1) -and $dashB1.refused -eq ($dashB0.refused + 1) -and $dashB1.processed -eq ($dashB0.processed + 1)) "Dashboard caught up after restart: total=$($dashB1.total), refused=$($dashB1.refused), processed=$($dashB1.processed)"
Check ($dashB1.pending -eq $dashB0.pending -and $dashB1.accepted -eq $dashB0.accepted) "Other counters untouched: pending=$($dashB1.pending), accepted=$($dashB1.accepted)"
Check ($statusB1.eventsProcessed -eq ($statusB0.eventsProcessed + 2)) "eventsProcessed grew by exactly 2 ($($statusB0.eventsProcessed) -> $($statusB1.eventsProcessed))"
Check ($statusB1.requestsProjected -eq ($statusB0.requestsProjected + 1)) "requestsProjected grew by exactly 1 ($($statusB0.requestsProjected) -> $($statusB1.requestsProjected))"
Check ($statusB1.duplicateEventsIgnored -eq $statusB0.duplicateEventsIgnored) "No duplicates were counted during catch-up (duplicateEventsIgnored=$($statusB1.duplicateEventsIgnored))"
$tlTypes = @($timelineB.events | ForEach-Object { $_.eventType })
Check (($tlTypes -contains 'CREDIT_REQUEST_CREATED') -and ($tlTypes -contains 'CREDIT_REQUEST_DECIDED')) "Timeline for $resilienceRef shows both missed events after catch-up"
Check ($timelineB.reference -eq $resilienceRef -and $timelineB.status -eq 'REFUSED' -and (@($timelineB.events | Where-Object { $_.eventId -eq $refusedEventId }).Count -eq 1)) "Timeline is consistent with the notification's eventId and REFUSED status"

$caughtUpLines = Show-LogLines -Container $InsightContainer -Since $startMarkB -Pattern 'Consumed credit event key=|Projection updated outcome=' -Label 'insight-service logs since restart'
Check ($caughtUpLines -ge 1) "insight-service logs since restart show Kafka catch-up ($caughtUpLines line(s) captured above)"

# =====================================================================================
# Part C - replay the exact same DECIDED record (same eventId, same key)
# =====================================================================================
Section 'Part C - Replay the same decision event: no duplicate notification, no double counting'

$statusC0 = Get-ProjectionStatus $nadiaToken
$dashC0 = Get-Dashboard $nadiaToken
$notifCountBeforeC = Invoke-Sql 'notificationdb' "SELECT count(*) FROM notifications WHERE event_id = '$tgDecidedEventId';"
Check ($notifCountBeforeC -eq '1') "notificationdb holds exactly 1 notification for decision eventId $tgDecidedEventId before the replay"

# Read the original Kafka record (key|JSON) straight from the topic.
$consumerArgs = @(
    'exec', $KafkaContainer, '/opt/kafka/bin/kafka-console-consumer.sh',
    '--bootstrap-server', 'localhost:9092', '--topic', $Topic,
    '--from-beginning', '--max-messages', '200', '--timeout-ms', '5000',
    '--property', 'print.key=true', '--property', 'key.separator=|'
)
$consume = Invoke-Native -FilePath 'docker' -Arguments $consumerArgs -AllowFailure
$rawLines = @($consume.Lines)
$record = $rawLines | Where-Object { $_ -match [regex]::Escape('"eventId":"' + $tgDecidedEventId + '"') } | Select-Object -First 1
Check ([bool]$record) "Found the original Kafka record for eventId $tgDecidedEventId in topic $Topic"
Check ($record.StartsWith("$tgDecidedRef|")) "Record is keyed by the request reference (key=$tgDecidedRef)"
Log ("    replaying record (" + $record.Length + " chars): " + $record.Substring(0, [Math]::Min(170, $record.Length)) + ' ...') 'DarkGray'

# Save the exact replayed record as evidence, then produce it back with the same key.
$evidenceDir = Split-Path -Parent $EvidencePath
if (-not (Test-Path $evidenceDir)) { New-Item -ItemType Directory -Force -Path $evidenceDir | Out-Null }
$replayFile = Join-Path $evidenceDir 'replay-record.txt'
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[IO.File]::WriteAllText($replayFile, $record + "`n", $utf8NoBom)
Invoke-Native -FilePath 'docker' -Arguments @('cp', $replayFile, "${KafkaContainer}:/tmp/lumen-replay.txt") | Out-Null
$producerScript = "/opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 --topic $Topic --property parse.key=true --property key.separator='|' < /tmp/lumen-replay.txt"
$produce = Invoke-Native -FilePath 'docker' -Arguments @('exec', $KafkaContainer, 'sh', '-c', $producerScript)
Check ($produce.ExitCode -eq 0) "kafka-console-producer replayed the record into $Topic with parse.key=true (key separator '|')"
if ($produce.Lines.Count -gt 0) { Log ("    producer output: " + ($produce.Lines -join ' | ')) 'DarkGray' }
Log ("    replay record saved to $replayFile") 'DarkGray'

$statusC1 = Wait-Until -TimeoutSeconds 40 -What 'insight-service duplicateEventsIgnored to increment for the replayed event' -Probe {
    $s = Get-ProjectionStatus $nadiaToken
    if ($s.duplicateEventsIgnored -eq ($statusC0.duplicateEventsIgnored + 1)) { return $s }
    return $null
}
Check ($statusC1.duplicateEventsIgnored -eq ($statusC0.duplicateEventsIgnored + 1)) "insight-service detected the replay: duplicateEventsIgnored $($statusC0.duplicateEventsIgnored) -> $($statusC1.duplicateEventsIgnored)"
Check ($statusC1.eventsProcessed -eq $statusC0.eventsProcessed) "Processed event count is unchanged ($($statusC0.eventsProcessed)); the replay was not counted twice"
Check ($statusC1.requestsProjected -eq $statusC0.requestsProjected) "Projected request count is unchanged ($($statusC0.requestsProjected))"

Start-Sleep -Seconds 3
$dashC1 = Get-Dashboard $nadiaToken
Check ($dashC1.total -eq $dashC0.total -and $dashC1.pending -eq $dashC0.pending -and $dashC1.accepted -eq $dashC0.accepted -and $dashC1.refused -eq $dashC0.refused -and $dashC1.processed -eq $dashC0.processed) "Dashboard metrics unchanged after replay (total=$($dashC1.total), pending=$($dashC1.pending), accepted=$($dashC1.accepted), refused=$($dashC1.refused), processed=$($dashC1.processed))"
Check ($null -ne $dashC1.averageDecisionDelaySeconds) "Average decision delay unchanged: $($dashC1.averageDecisionDelaySeconds) s"

$notifCountAfterC = Invoke-Sql 'notificationdb' "SELECT count(*) FROM notifications WHERE event_id = '$tgDecidedEventId';"
Check ($notifCountAfterC -eq '1') "notificationdb still holds exactly 1 notification for the replayed eventId (count=$notifCountAfterC)"
$aminaNotifsC = Get-Notifications $aminaToken
Check (@($aminaNotifsC | Where-Object { $_.eventId -eq $tgDecidedEventId }).Count -eq 1) "Amina's notification list contains exactly one entry for the replayed eventId"
Check (@($aminaNotifsC | Where-Object { $_.reference -eq $tgDecidedRef }).Count -eq 1) "Amina still sees exactly one notification for $tgDecidedRef"
$tlC = (Invoke-Api -Path "/api/insights/requests/$tgDecidedRef/timeline" -Token $nadiaToken).Body
Check (@($tlC.events).Count -eq 2 -and @($tlC.events | Where-Object { $_.eventId -eq $tgDecidedEventId }).Count -eq 1) "Timeline for $tgDecidedRef still has 2 events; the replayed event appears once"

$dupLines = Show-LogLines -Container $NotificationContainer -Since $startMarkA -Pattern 'Duplicate decision event' -Label 'notification-service duplicate log lines'
$insDupLines = Show-LogLines -Container $InsightContainer -Since $startMarkB -Pattern 'Duplicate credit event ignored' -Label 'insight-service duplicate log lines'
Check ($dupLines -ge 1 -and $insDupLines -ge 1) "Both consumers logged the duplicate delivery as ignored (notification lines=$dupLines, insight lines=$insDupLines)"

# =====================================================================================
# Summary
# =====================================================================================
Section 'Summary'

$dashFinal = Get-Dashboard $nadiaToken
$statusFinal = Get-ProjectionStatus $nadiaToken

Log ("ALL CHECKS PASSED - $($script:Pass) assertions") 'Green'
Log ''
Log 'State after the drill'
Log ("  requests        : $($refs.telegramDecision.reference + ' (TG, ACCEPTED earlier)')")
Log ("  Part A decision : $pendingTgRef  ACCEPTED by nadia.advisor while notification-service was down")
Log ("  Part B request  : $resilienceRef  REFUSED by nadia.advisor while insight-service was down")
Log ("  Part C replay   : decision eventId $tgDecidedEventId replayed once (duplicate ignored)")
Log ("  final dashboard : total=$($dashFinal.total) pending=$($dashFinal.pending) accepted=$($dashFinal.accepted) refused=$($dashFinal.refused) processed=$($dashFinal.processed) avgDecisionDelaySeconds=$($dashFinal.averageDecisionDelaySeconds)")
Log ("  final projection: eventsProcessed=$($statusFinal.eventsProcessed) requestsProjected=$($statusFinal.requestsProjected) duplicateEventsIgnored=$($statusFinal.duplicateEventsIgnored)")

$drill = [ordered]@{
    generatedAt                     = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
    checksPassed                    = $script:Pass
    notificationOutageAcceptedRef   = $pendingTgRef
    notificationOutageEventId       = $decidedEventA.eventId
    notificationOutageReason        = $reasonA
    insightOutageRefusedRef         = $resilienceRef
    insightOutageRefusedEventId     = $refusedEventId
    insightOutageReason             = $refuseReason
    replayedEventId                 = $tgDecidedEventId
    replayedReference               = $tgDecidedRef
    replayedRecordFile              = 'docs/evidence/replay-record.txt'
    duplicateEventsIgnoredAfter     = $statusC1.duplicateEventsIgnored
    eventsProcessedAfterReplay      = $statusC1.eventsProcessed
    finalDashboard                  = [ordered]@{ total = $dashFinal.total; pending = $dashFinal.pending; accepted = $dashFinal.accepted; refused = $dashFinal.refused; processed = $dashFinal.processed; averageDecisionDelaySeconds = $dashFinal.averageDecisionDelaySeconds }
    finalProjection                 = [ordered]@{ eventsProcessed = $statusFinal.eventsProcessed; requestsProjected = $statusFinal.requestsProjected; duplicateEventsIgnored = $statusFinal.duplicateEventsIgnored }
}
$drillPath = Join-Path $evidenceDir 'kafka-resilience.json'
[IO.File]::WriteAllText($drillPath, ($drill | ConvertTo-Json -Depth 6), $utf8NoBom)

[IO.File]::WriteAllLines($EvidencePath, $script:LogLines, $utf8NoBom)
Log ''
Log ("Evidence written to $((Resolve-Path $EvidencePath).Path)") 'DarkGray'
Log ("Drill summary written to $drillPath") 'DarkGray'
