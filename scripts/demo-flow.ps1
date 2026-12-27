<#
.SYNOPSIS
    Lumen E-Bank - live end-to-end demo and verification flow.

.DESCRIPTION
    Drives the complete required scenario against the running Docker Compose stack
    (see docker-compose.yml) through the public API Gateway, Keycloak and the built-in
    Telegram Sandbox:

      Part 1  Same client (Amina) submits one WEB request and one TELEGRAM request (via MCP).
      Part 2  Advisor (Nadia) sees both requests and decides the Telegram one with a reason.
      Part 3  Kafka fan-out: client notification, dashboard KPIs, timeline, event ledger.
      Part 4  Access control: wrong client, client vs advisor, anonymous, tampered JWT.
      Part 5  Abandoned / cancelled Telegram conversations never create a request.
      Part 6  Optional demo data so the dashboards and screenshots are meaningful.

    Re-runnable: assertions are expressed as deltas against the metrics captured at start.
    Use `-SkipSeed` to skip Part 6. Use `docker compose down -v` for a clean slate.

.NOTES
    Requires Windows PowerShell 5.1+ or PowerShell 7+. No external modules.
#>
param(
    [string]$Gateway = 'http://localhost:8090',
    [string]$Keycloak = 'http://localhost:8180',
    [string]$Realm = 'lumenbank',
    [string]$ClientId = 'lumen-web',
    [switch]$SkipSeed,
    [string]$EvidencePath = (Join-Path $PSScriptRoot '..\docs\evidence\demo-flow-output.txt'),
    [string]$RefsPath = (Join-Path $PSScriptRoot '..\docs\evidence\demo-refs.json')
)

$ErrorActionPreference = 'Stop'
$script:LogLines = New-Object System.Collections.Generic.List[string]
$script:Transcript = New-Object System.Collections.Generic.List[object]
$script:Pass = 0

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
    if (-not $Condition) {
        throw "CHECK FAILED: $Message"
    }
    Pass $Message
}

# Windows PowerShell 5.1 decodes JSON responses that omit a charset as Latin-1, which turns
# UTF-8 emoji and punctuation into mojibake. Re-decode those bodies so evidence stays clean.
function Repair-Utf8([string]$Text) {
    if ($PSVersionTable.PSVersion.Major -ge 6 -or [string]::IsNullOrEmpty($Text)) { return $Text }
    if ($Text -notmatch '[\u00C2-\u00F4][\u0080-\u00BF]') { return $Text }
    try {
        $latin1 = [Text.Encoding]::GetEncoding(28591)
        return [Text.Encoding]::UTF8.GetString($latin1.GetBytes($Text))
    }
    catch { return $Text }
}

function Invoke-Api {
    param(
        [string]$Method = 'GET',
        [string]$Path,
        [string]$Token,
        [object]$Body,
        [hashtable]$Headers = @{}
    )
    $uri = "$Gateway$Path"
    $h = @{ Accept = 'application/json' }
    foreach ($k in $Headers.Keys) { $h[$k] = $Headers[$k] }
    if ($Token) { $h['Authorization'] = "Bearer $Token" }
    $params = @{
        Method           = $Method
        Uri              = $uri
        Headers          = $h
        UseBasicParsing  = $true
        TimeoutSec       = 30
    }
    if ($null -ne $Body) {
        $params['ContentType'] = 'application/json'
        $params['Body'] = ($Body | ConvertTo-Json -Depth 8 -Compress)
    }
    try {
        $resp = Invoke-WebRequest @params
        $rawContent = Repair-Utf8 ([string]$resp.Content)
        $parsed = $null
        if ($rawContent) {
            try { $parsed = $rawContent | ConvertFrom-Json } catch { $parsed = $rawContent }
        }
        return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $parsed; Raw = $rawContent }
    }
    catch {
        $r = $_.Exception.Response
        if ($null -eq $r) {
            throw "No HTTP response from $Method $uri : $($_.Exception.Message)"
        }
        $status = [int]$r.StatusCode
        $raw = ''
        try {
            $stream = $r.GetResponseStream()
            if ($stream) {
                $reader = New-Object System.IO.StreamReader($stream, [Text.Encoding]::UTF8)
                $raw = $reader.ReadToEnd()
                $reader.Close()
            }
        } catch { }
        $parsed = $null
        if ($raw) {
            try { $parsed = $raw | ConvertFrom-Json } catch { $parsed = $raw }
        }
        return [pscustomobject]@{ Status = $status; Body = $parsed; Raw = $raw }
    }
}

function Get-Token {
    param([string]$Username, [string]$Password)
    $uri = "$Keycloak/realms/$Realm/protocol/openid-connect/token"
    $body = @{
        grant_type = 'password'
        client_id  = $ClientId
        username   = $Username
        password   = $Password
        scope      = 'openid profile email'
    }
    $resp = Invoke-RestMethod -Method Post -Uri $uri -Body $body -ContentType 'application/x-www-form-urlencoded'
    $payload = $resp.access_token.Split('.')[1].Replace('-', '+').Replace('_', '/')
    while ($payload.Length % 4 -ne 0) { $payload += '=' }
    $claims = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($payload)) | ConvertFrom-Json
    return [pscustomobject]@{ Token = $resp.access_token; Claims = $claims }
}

function Get-Claim($TokenInfo, [string]$Name) {
    return $TokenInfo.Claims.$Name
}

function Send-Bot {
    param([string]$ChatId, [string]$Text)
    $res = Invoke-Api -Method POST -Path '/api/bot/simulator/messages' -Body @{ chatId = $ChatId; text = $Text }
    if ($res.Status -ne 200) { throw "Sandbox message '$Text' failed with HTTP $($res.Status): $($res.Raw)" }
    $script:Transcript.Add([pscustomobject]@{
            chatId   = $ChatId
            text     = $Text
            replies  = @($res.Body.replies)
            state    = $res.Body.state
            repliedAt = $res.Body.repliedAt
        })
    return $res.Body
}

function Show-BotTurn {
    param([string]$Outbound, $Turn)
    $joined = (($Turn.replies | ForEach-Object { ($_ -replace "`r?`n", ' | ') }) -join ' // ')
    Log ("    > $Outbound")
    foreach ($line in $Turn.replies) {
        $single = $line -replace "`r?`n", ' | '
        Log ("    < $single") 'DarkGray'
    }
    Log ("      {state=$($Turn.state)}") 'DarkGray'
}

function Wait-Until {
    param(
        [scriptblock]$Probe,
        [string]$What,
        [int]$TimeoutSeconds = 30,
        [int]$IntervalMs = 600
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $value = & $Probe
        if ($value) { return $value }
        Start-Sleep -Milliseconds $IntervalMs
    }
    throw "Timed out after $TimeoutSeconds s waiting for: $What"
}

function Uri-Escape([string]$Value) {
    return [uri]::EscapeDataString($Value)
}

function Add-Utc([double]$Hours) {
    return (Get-Date).ToUniversalTime().AddHours($Hours)
}

# =====================================================================================
# Part 0 - Connectivity and tokens
# =====================================================================================
Section 'Part 0 - Connectivity, OIDC tokens and service roles'

$gatewayHealth = (Invoke-Api -Path '/actuator/health').Body
Check ($gatewayHealth.status -eq 'UP') "Gateway is UP at $Gateway"

$realmDoc = Invoke-RestMethod -Uri "$Keycloak/realms/$Realm/.well-known/openid-configuration"
Check ($realmDoc.issuer -eq "$Keycloak/realms/$Realm") "Keycloak OIDC discovery reachable (issuer $($realmDoc.issuer))"

# After a fresh `docker compose up`, Eureka registration can take up to ~60 s to propagate to the Gateway.
$botInfo = Wait-Until -TimeoutSeconds 90 -What 'telegram-mcp-bot to appear behind the Gateway (Eureka propagation)' -Probe {
    $r = Invoke-Api -Path '/api/bot/info'
    if ($r.Status -eq 200 -and $r.Body -and $r.Body.service -eq 'telegram-mcp-bot') { return $r.Body }
    return $null
}
Check ($botInfo.service -eq 'telegram-mcp-bot') "Bot service reachable through the Gateway (mode=$($botInfo.mode), transport=$($botInfo.transport))"

$amina = Get-Token 'amina.client' 'Amina2026!'
$youssef = Get-Token 'youssef.client' 'Youssef2026!'
$nadia = Get-Token 'nadia.advisor' 'Nadia2026!'

Check ($amina.Claims.preferred_username -eq 'amina.client' -and ($amina.Claims.realm_access.roles -contains 'CLIENT')) "amina.client authenticated - role CLIENT"
Check ($youssef.Claims.preferred_username -eq 'youssef.client' -and ($youssef.Claims.realm_access.roles -contains 'CLIENT')) "youssef.client authenticated - role CLIENT"
Check ($nadia.Claims.preferred_username -eq 'nadia.advisor' -and ($nadia.Claims.realm_access.roles -contains 'ADVISOR')) "nadia.advisor authenticated - role ADVISOR"
Log ("    token sub (Amina): $($amina.Claims.sub)") 'DarkGray'

$aminaChat = 'sandbox-' + $amina.Claims.sub.Substring(0, 8)
$youssefChat = 'sandbox-' + $youssef.Claims.sub.Substring(0, 8)

$aminaBaseCount = @((Invoke-Api -Path '/api/credit/requests' -Token $amina.Token).Body).Count
Log ("    baseline Amina request count: $aminaBaseCount") 'DarkGray'

# Baseline dashboard snapshot so the script can be re-run on a non-empty database.
$baseDashRes = Invoke-Api -Path '/api/insights/dashboard' -Token $nadia.Token
Check ($baseDashRes.Status -eq 200) "Advisor dashboard reachable at start"
$baseDash = $baseDashRes.Body
$baseWebTotal = [int]$baseDash.byChannel.WEB.total
$baseTgTotal = [int]$baseDash.byChannel.TELEGRAM.total
Log ("    baseline dashboard: total=$($baseDash.total) pending=$($baseDash.pending) accepted=$($baseDash.accepted) refused=$($baseDash.refused) processed=$($baseDash.processed)") 'DarkGray'
Log ("    baseline channels : WEB total=$baseWebTotal  TELEGRAM total=$baseTgTotal") 'DarkGray'

# =====================================================================================
# Part 1 - Same client submits two requests: WEB (Angular API) and TELEGRAM (MCP)
# =====================================================================================
Section 'Part 1 - Same client (Amina) submits one WEB request and one TELEGRAM request'

# --- 1a. WEB submission (the Angular wizard calls exactly this endpoint) -------------
$webIdemKey = 'demo-amina-web-' + [guid]::NewGuid().ToString('N')
$webAmount = 48000
$webDuration = 24
$webCreate = Invoke-Api -Method POST -Path '/api/credit/requests' -Token $amina.Token -Body @{ amount = $webAmount; durationMonths = $webDuration } -Headers @{ 'Idempotency-Key' = $webIdemKey }
Check ($webCreate.Status -eq 201) "WEB submission accepted (HTTP 201)"
$webRef = $webCreate.Body.reference
Check ($webRef -match '^LB-CR-[A-Z0-9]{6}$') "WEB submission returned reference $webRef"
Check ($webCreate.Body.status -eq 'PENDING' -and $webCreate.Body.channel -eq 'WEB') "WEB request is PENDING on channel WEB"
Check ($webCreate.Body.clientUsername -eq 'amina.client') "WEB request bound to verified identity amina.client"
Check ($webCreate.Body.amount -eq $webAmount -and $webCreate.Body.durationMonths -eq $webDuration) "WEB request persisted amount=$webAmount, duration=$webDuration months"

$webReplay = Invoke-Api -Method POST -Path '/api/credit/requests' -Token $amina.Token -Body @{ amount = $webAmount; durationMonths = $webDuration } -Headers @{ 'Idempotency-Key' = $webIdemKey }
Check ($webReplay.Status -eq 200 -and $webReplay.Body.reference -eq $webRef) "Idempotent retry (same Idempotency-Key) returns the same reference $webRef with HTTP 200 (no duplicate)"

# --- 1b. TELEGRAM submission: link from authenticated session, then chat via MCP -----
$linkRes = Invoke-Api -Method POST -Path '/api/credit/telegram/link-codes' -Token $amina.Token
Check ($linkRes.Status -eq 201 -and $linkRes.Body.code) "Amina generated a one-time link code from her authenticated session"
$linkCode = $linkRes.Body.code
Log ("    link code=$linkCode expiresAt=$($linkRes.Body.expiresAt) ttl=$($linkRes.Body.ttlSeconds)s deepLink=$($linkRes.Body.deepLink)") 'DarkGray'

$turn = Send-Bot $aminaChat "/link $linkCode"; Show-BotTurn "/link $linkCode" $turn
Check ((($turn.replies -join ' ') -match 'Linked!')) "Telegram chat $aminaChat linked to Amina's E-Bank identity"
$turn = Send-Bot $aminaChat 'APPLY'; Show-BotTurn 'APPLY' $turn
Check ($turn.state -eq 'AWAITING_AMOUNT') "Bot asks for the amount (state AWAITING_AMOUNT)"
$turn = Send-Bot $aminaChat '36000'; Show-BotTurn '36000' $turn
Check ($turn.state -eq 'AWAITING_DURATION') "Bot asks for the duration (state AWAITING_DURATION)"
$turn = Send-Bot $aminaChat '18'; Show-BotTurn '18' $turn
Check ($turn.state -eq 'AWAITING_CONFIRMATION') "Bot shows the summary and waits for explicit CONFIRM (state AWAITING_CONFIRMATION)"

# Before CONFIRM, no request may exist yet.
$aminaBeforeConfirm = (Invoke-Api -Path '/api/credit/requests' -Token $amina.Token).Body
Check (@($aminaBeforeConfirm).Count -eq ($aminaBaseCount + 1) -and (@($aminaBeforeConfirm | Where-Object { $_.reference -eq $webRef }).Count -eq 1)) "Before CONFIRM only the new WEB request exists for Amina (no request created by the summary step)"

$turn = Send-Bot $aminaChat 'CONFIRM'; Show-BotTurn 'CONFIRM' $turn
$tgSummary = ($turn.replies -join "`n")
$tgMatch = [regex]::Match($tgSummary, 'LB-CR-[A-Z0-9]{6}')
Check ($tgMatch.Success) "Bot returned a credit reference through MCP"
$tgRef = $tgMatch.Value
Check ($turn.state -eq 'IDLE') "Conversation returned to IDLE after submission"
Check ($tgRef -ne $webRef) "Telegram request reference $tgRef is distinct from the WEB reference $webRef"

$aminaList = (Invoke-Api -Path '/api/credit/requests' -Token $amina.Token).Body
$tgView = $aminaList | Where-Object { $_.reference -eq $tgRef }
Check (@($aminaList).Count -eq ($aminaBaseCount + 2)) "Amina's Angular space now lists both new requests (WEB + TELEGRAM)"
Check ($null -ne $tgView -and $tgView.channel -eq 'TELEGRAM' -and $tgView.status -eq 'PENDING') "Telegram request $tgRef is stored as PENDING on channel TELEGRAM"
Check ($tgView.amount -eq 36000 -and $tgView.durationMonths -eq 18) "Telegram request persisted amount=36000, duration=18 months"
Check ($tgView.clientUsername -eq 'amina.client') "Telegram request bound to verified identity amina.client (not to the chatId)"

$statusTurn = Send-Bot $aminaChat "/status $tgRef"; Show-BotTurn "/status $tgRef" $statusTurn
Check ((($statusTurn.replies -join ' ') -match [regex]::Escape($tgRef)) -and (($statusTurn.replies -join ' ') -match 'PENDING')) "Bot /status $tgRef reports PENDING from the shared credit microservice"

$tgDetail = Invoke-Api -Path "/api/credit/requests/$tgRef" -Token $amina.Token
Check ($tgDetail.Status -eq 200 -and $tgDetail.Body.channel -eq 'TELEGRAM') "Telegram request $tgRef appears in Amina's Angular space (GET /api/credit/requests/$tgRef)"

# =====================================================================================
# Part 2 - Advisor sees both requests and decides the Telegram one with a reason
# =====================================================================================
Section 'Part 2 - Advisor (Nadia) sees both requests and decides the Telegram request'

$advisorList = (Invoke-Api -Path '/api/credit/requests' -Token $nadia.Token).Body
$advisorRefs = @($advisorList | ForEach-Object { $_.reference })
Check (($advisorRefs -contains $webRef) -and ($advisorRefs -contains $tgRef)) "Advisor's queue contains both WEB $webRef and TELEGRAM $tgRef"

$filtered = (Invoke-Api -Path '/api/credit/requests?channel=TELEGRAM&status=PENDING' -Token $nadia.Token).Body
$filteredRefs = @($filtered | ForEach-Object { $_.reference })
Check (($filteredRefs -contains $tgRef) -and ($filteredRefs -notcontains $webRef)) "Advisor can filter the queue (channel=TELEGRAM&status=PENDING returns $tgRef only)"

$advisorDetail = Invoke-Api -Path "/api/credit/requests/$tgRef" -Token $nadia.Token
Check ($advisorDetail.Status -eq 200 -and $advisorDetail.Body.channel -eq 'TELEGRAM') "Advisor can open the Telegram request detail"

$acceptReason = 'Verified income and clean repayment history; approved for 18 months.'
$decisionRes = Invoke-Api -Method POST -Path "/api/credit/requests/$tgRef/decision" -Token $nadia.Token -Body @{ decision = 'ACCEPTED'; reason = $acceptReason }
Check ($decisionRes.Status -eq 200) "Advisor decision accepted (HTTP 200)"
Check ($decisionRes.Body.status -eq 'ACCEPTED' -and $decisionRes.Body.decisionReason -eq $acceptReason) "Telegram request $tgRef is now ACCEPTED with the advisor's reason"
Check ($decisionRes.Body.decidedBy -eq 'nadia.advisor' -and $decisionRes.Body.decidedAt) "Decision records advisor nadia.advisor and a decision timestamp"
Check ($null -ne $decisionRes.Body.decisionDelaySeconds -and [double]$decisionRes.Body.decisionDelaySeconds -ge 0) "Decision delay computed: $($decisionRes.Body.decisionDelaySeconds) s"

$reDecide = Invoke-Api -Method POST -Path "/api/credit/requests/$tgRef/decision" -Token $nadia.Token -Body @{ decision = 'REFUSED'; reason = 'Attempt to overwrite the first decision.' }
Check ($reDecide.Status -eq 409) "A second decision on $tgRef is rejected with HTTP 409 CONFLICT"
$afterReDecide = (Invoke-Api -Path "/api/credit/requests/$tgRef" -Token $nadia.Token).Body
Check ($afterReDecide.status -eq 'ACCEPTED' -and $afterReDecide.decisionReason -eq $acceptReason) "Original decision is retained (ACCEPTED, original reason)"

$missingReason = Invoke-Api -Method POST -Path "/api/credit/requests/$webRef/decision" -Token $nadia.Token -Body @{ decision = 'REFUSED'; reason = '' }
Check ($missingReason.Status -eq 400) "Advisor decision without a reason is rejected (HTTP 400 VALIDATION_ERROR)"

$statusTurn = Send-Bot $aminaChat "/status $tgRef"; Show-BotTurn "/status $tgRef" $statusTurn
Check ((($statusTurn.replies -join ' ') -match 'ACCEPTED')) "Bot /status $tgRef now reports ACCEPTED (shared state across channels)"

# =====================================================================================
# Part 3 - Kafka fan-out: notification, dashboard, timeline, ledger
# =====================================================================================
Section 'Part 3 - Kafka event fan-out: notification-service and insight-service read model'

$notification = Wait-Until -TimeoutSeconds 40 -What "notification for $tgRef" -Probe {
    $r = Invoke-Api -Path '/api/notifications' -Token $amina.Token
    if ($r.Status -eq 200 -and $r.Body) {
        $match = @($r.Body) | Where-Object { $_.reference -eq $tgRef } | Select-Object -First 1
        if ($match) { return $match }
    }
    return $null
}
Check ($notification.decision -eq 'ACCEPTED' -and $notification.reason -eq $acceptReason) "Client notification stored for Amina: ACCEPTED with the advisor's reason"
Check ([guid]::Parse($notification.eventId) -and $notification.id) "Notification carries a unique eventId ($($notification.eventId))"
Check (-not $notification.read) "New notification is unread"
Log ("    notification title: $($notification.title)") 'DarkGray'
Log ("    notification body : $($notification.message)") 'DarkGray'

$dashAfterDecision = Wait-Until -TimeoutSeconds 40 -What 'dashboard projection of the Telegram decision' -Probe {
    $r = Invoke-Api -Path '/api/insights/dashboard' -Token $nadia.Token
    if ($r.Status -eq 200 -and $r.Body.total -ge ($baseDash.total + 2) -and $r.Body.processed -ge ($baseDash.processed + 1)) { return $r.Body }
    return $null
}
Check ($dashAfterDecision.accepted -eq ($baseDash.accepted + 1) -and $dashAfterDecision.pending -eq ($baseDash.pending + 1) -and $dashAfterDecision.refused -eq $baseDash.refused) "Dashboard updated after the Telegram decision: accepted +1, pending +1, refused unchanged (total=$($dashAfterDecision.total), processed=$($dashAfterDecision.processed))"
Check ($dashAfterDecision.byChannel.TELEGRAM.accepted -eq ($baseDash.byChannel.TELEGRAM.accepted + 1) -and $dashAfterDecision.byChannel.TELEGRAM.total -eq ($baseTgTotal + 1)) "Dashboard channel split counts the Telegram channel (telegram total=$($dashAfterDecision.byChannel.TELEGRAM.total), accepted=$($dashAfterDecision.byChannel.TELEGRAM.accepted))"
Check ($null -ne $dashAfterDecision.averageDecisionDelaySeconds) "Average deposit-to-decision delay available: $($dashAfterDecision.averageDecisionDelaySeconds) s"
Log ("    projection: $($dashAfterDecision.projection | ConvertTo-Json -Compress)") 'DarkGray'

$timeline = (Invoke-Api -Path "/api/insights/requests/$tgRef/timeline" -Token $nadia.Token).Body
Check ($timeline.reference -eq $tgRef -and $timeline.channel -eq 'TELEGRAM' -and $timeline.status -eq 'ACCEPTED') "Per-reference timeline projected for $tgRef (TELEGRAM, ACCEPTED)"
$timelineTypes = @($timeline.events | ForEach-Object { $_.eventType })
Check (($timelineTypes -contains 'CREDIT_REQUEST_CREATED') -and ($timelineTypes -contains 'CREDIT_REQUEST_DECIDED')) "Timeline lists both CREDIT_REQUEST_CREATED and CREDIT_REQUEST_DECIDED events (count=$($timeline.events.Count))"
Check (@($timeline.events | Where-Object { $_.eventType -eq 'CREDIT_REQUEST_DECIDED' })[0].summary -match 'ACCEPTED') "Timeline decision event summary reflects ACCEPTED and the reason"
foreach ($ev in $timeline.events) { Log ("    timeline: $($ev.eventType) eventId=$($ev.eventId) occurredAt=$($ev.occurredAt)") 'DarkGray' }

$ledger = (Invoke-Api -Path '/api/insights/events?limit=100' -Token $nadia.Token).Body
$ledgerTg = @($ledger | Where-Object { $_.reference -eq $tgRef })
$ledgerWeb = @($ledger | Where-Object { $_.reference -eq $webRef })
Check (@($ledgerTg).Count -eq 2) "Event ledger contains 2 events for $tgRef"
Check (@($ledgerWeb).Count -eq 1 -and $ledgerWeb[0].eventType -eq 'CREDIT_REQUEST_CREATED') "Event ledger contains the WEB creation event for $webRef"
$eventIds = @($ledger | ForEach-Object { $_.eventId })
Check (@($eventIds | Sort-Object -Unique).Count -eq @($eventIds).Count) "Every event in the ledger has a unique eventId ($(@($eventIds).Count) events)"
$tgCreatedEvent = @($ledgerTg | Where-Object { $_.eventType -eq 'CREDIT_REQUEST_CREATED' })[0]
$tgDecidedEvent = @($ledgerTg | Where-Object { $_.eventType -eq 'CREDIT_REQUEST_DECIDED' })[0]
$webCreatedEvent = @($ledgerWeb | Where-Object { $_.eventType -eq 'CREDIT_REQUEST_CREATED' })[0]
Check ($tgCreatedEvent.kafkaKey -eq $tgRef -and $tgDecidedEvent.kafkaKey -eq $tgRef) "Kafka records are keyed by reference (key=$($tgDecidedEvent.kafkaKey))"
Check ($tgDecidedEvent.channel -eq 'TELEGRAM' -and $tgCreatedEvent.channel -eq 'TELEGRAM') "Events carry channel TELEGRAM for the MCP-submitted request"

$projStatus = (Invoke-Api -Path '/api/insights/status' -Token $nadia.Token).Body
Check ($projStatus.eventsProcessed -ge ($baseDash.projection.eventsProcessed + 3)) "Projection status reports processed events (eventsProcessed=$($projStatus.eventsProcessed), duplicateEventsIgnored=$($projStatus.duplicateEventsIgnored))"
Log ("    projection status: $($projStatus | ConvertTo-Json -Compress)") 'DarkGray'

# =====================================================================================
# Part 4 - Access control (Keycloak roles enforced server-side)
# =====================================================================================
Section 'Part 4 - Access control: ownership, roles and authentication'

$youssefWeb = Invoke-Api -Method POST -Path '/api/credit/requests' -Token $youssef.Token -Body @{ amount = 120000; durationMonths = 36 } -Headers @{ 'Idempotency-Key' = ('demo-youssef-web-' + [guid]::NewGuid().ToString('N')) }
Check ($youssefWeb.Status -eq 201 -and $youssefWeb.Body.clientUsername -eq 'youssef.client') "Youssef submitted his own WEB request $($youssefWeb.Body.reference)"
$youssefPendingRef = $youssefWeb.Body.reference

$yList = (Invoke-Api -Path '/api/credit/requests' -Token $youssef.Token).Body
$yRefs = @($yList | ForEach-Object { $_.reference })
Check (($yRefs -contains $youssefPendingRef) -and ($yRefs -notcontains $webRef) -and ($yRefs -notcontains $tgRef)) "Youssef's request list contains only his own requests (Amina's $webRef / $tgRef are hidden)"

$yReadAmina = Invoke-Api -Path "/api/credit/requests/$tgRef" -Token $youssef.Token
Check ($yReadAmina.Status -eq 403) "Youssef cannot read Amina's Telegram request $tgRef (HTTP 403 FORBIDDEN)"
$yReadAminaWeb = Invoke-Api -Path "/api/credit/requests/$webRef" -Token $youssef.Token
Check ($yReadAminaWeb.Status -eq 403) "Youssef cannot read Amina's WEB request $webRef (HTTP 403 FORBIDDEN)"

$aminaDecide = Invoke-Api -Method POST -Path "/api/credit/requests/$webRef/decision" -Token $amina.Token -Body @{ decision = 'ACCEPTED'; reason = 'Client trying to approve own request.' }
Check ($aminaDecide.Status -eq 403) "CLIENT cannot decide a request (Amina -> decision endpoint = HTTP 403)"
$aminaDecideOwnTg = Invoke-Api -Method POST -Path "/api/credit/requests/$tgRef/decision" -Token $amina.Token -Body @{ decision = 'REFUSED'; reason = 'Client trying to change a decided request.' }
Check ($aminaDecideOwnTg.Status -eq 403) "CLIENT cannot change a decided request either (HTTP 403)"

$aminaDash = Invoke-Api -Path '/api/insights/dashboard' -Token $amina.Token
Check ($aminaDash.Status -eq 403) "CLIENT cannot access the advisor dashboard (HTTP 403)"
$aminaTimeline = Invoke-Api -Path "/api/insights/requests/$tgRef/timeline" -Token $amina.Token
Check ($aminaTimeline.Status -eq 403) "CLIENT cannot access the advisor timeline/read model (HTTP 403)"
$nadiaSubmit = Invoke-Api -Method POST -Path '/api/credit/requests' -Token $nadia.Token -Body @{ amount = 50000; durationMonths = 24 }
Check ($nadiaSubmit.Status -eq 403) "ADVISOR cannot submit a credit request (HTTP 403)"
$nadiaNotifications = Invoke-Api -Path '/api/notifications' -Token $nadia.Token
Check ($nadiaNotifications.Status -eq 403) "ADVISOR cannot read client notifications (HTTP 403)"
$nadiaFetchAmina = Invoke-Api -Path "/api/credit/requests/$webRef" -Token $nadia.Token
Check ($nadiaFetchAmina.Status -eq 200 -and $nadiaFetchAmina.Body.clientUsername -eq 'amina.client') "ADVISOR can view every client's request (HTTP 200)"
$youssefDash = Invoke-Api -Path '/api/insights/dashboard' -Token $youssef.Token
Check ($youssefDash.Status -eq 403) "CLIENT Youssef cannot access the advisor dashboard (HTTP 403)"

$anon = Invoke-Api -Path '/api/credit/requests'
Check ($anon.Status -eq 401) "Anonymous call to /api/credit/requests is rejected (HTTP 401)"
$anonInsights = Invoke-Api -Path '/api/insights/dashboard'
Check ($anonInsights.Status -eq 401) "Anonymous call to /api/insights/dashboard is rejected (HTTP 401)"
$tampered = $amina.Token.Substring(0, $amina.Token.Length - 4) + 'AAAA'
$tamperedRes = Invoke-Api -Path '/api/credit/requests' -Token $tampered
Check ($tamperedRes.Status -eq 401) "Tampered JWT signature is rejected (HTTP 401)"

$aminaNotifs = (Invoke-Api -Path '/api/notifications' -Token $amina.Token).Body
$yNotifs = (Invoke-Api -Path '/api/notifications' -Token $youssef.Token).Body
Check (@($yNotifs | Where-Object { $_.reference -eq $tgRef }).Count -eq 0) "Youssef does not receive Amina's notification (per-client notifications)"
Check (@($aminaNotifs | Where-Object { $_.reference -eq $tgRef }).Count -eq 1) "Amina has exactly one notification for $tgRef"

# =====================================================================================
# Part 5 - Abandoned / cancelled Telegram conversations create no request
# =====================================================================================
Section 'Part 5 - Abandoned and cancelled Telegram conversations create no request'

$yBefore = @((Invoke-Api -Path '/api/credit/requests' -Token $youssef.Token).Body).Count
Log ("    Youssef requests before abandoned-chat tests: $yBefore") 'DarkGray'

# 5a. Unlinked chat cannot submit.
$turn = Send-Bot 'sandbox-notlinked' 'APPLY'; Show-BotTurn 'APPLY (unlinked chat)' $turn
Check ((($turn.replies -join ' ') -match 'not linked')) "Unlinked chat cannot start a request (bot asks to link first)"

# 5b. Invalid link code is rejected.
$turn = Send-Bot 'sandbox-notlinked' '/link ZZZZZZZZ'; Show-BotTurn '/link ZZZZZZZZ' $turn
Check ((($turn.replies -join ' ') -match "couldn't link")) "Invalid link code is rejected by the bot"

# 5c. Link Youssef's sandbox chat, start a conversation, then CANCEL.
$yLink = (Invoke-Api -Method POST -Path '/api/credit/telegram/link-codes' -Token $youssef.Token).Body
$turn = Send-Bot $youssefChat "/link $($yLink.code)"; Show-BotTurn "/link $($yLink.code)" $turn
Check ((($turn.replies -join ' ') -match 'Linked!')) "Youssef's chat $youssefChat linked with a fresh one-time code"
$turn = Send-Bot $youssefChat 'APPLY'; Show-BotTurn 'APPLY' $turn
$turn = Send-Bot $youssefChat '42000'; Show-BotTurn '42000' $turn
$turn = Send-Bot $youssefChat '12'; Show-BotTurn '12' $turn
Check ($turn.state -eq 'AWAITING_CONFIRMATION') "Youssef reached the confirmation step (amount 42000, duration 12) without confirming"
$turn = Send-Bot $youssefChat 'CANCEL'; Show-BotTurn 'CANCEL' $turn
Check ($turn.state -eq 'IDLE' -and (($turn.replies -join ' ') -match 'No credit request was created')) "CANCEL discards the conversation and creates no request"
$yAfterCancel = (Invoke-Api -Path '/api/credit/requests' -Token $youssef.Token).Body
Check (@($yAfterCancel).Count -eq $yBefore) "Youssef still has $yBefore request(s) after CANCEL (none created)"

# 5d. Abandon without CANCEL: stop at the confirmation step and walk away.
$turn = Send-Bot $youssefChat 'APPLY'; Show-BotTurn 'APPLY' $turn
$turn = Send-Bot $youssefChat '55000'; Show-BotTurn '55000' $turn
$turn = Send-Bot $youssefChat '24'; Show-BotTurn '24' $turn
Check ($turn.state -eq 'AWAITING_CONFIRMATION') "Youssef reached the confirmation step for 55000 / 24 months and abandons the chat (no CONFIRM sent)"
Start-Sleep -Seconds 2
$yAfterAbandon = (Invoke-Api -Path '/api/credit/requests' -Token $youssef.Token).Body
Check (@($yAfterAbandon).Count -eq $yBefore) "Abandoned conversation created no request (Youssef still has $yBefore request(s))"
$amounts = @($yAfterAbandon | ForEach-Object { [double]$_.amount })
Check (($amounts -notcontains 42000) -and ($amounts -notcontains 55000)) "No request exists with the abandoned amounts 42000 or 55000"
$turn = Send-Bot $youssefChat 'CANCEL'; Show-BotTurn 'CANCEL (cleanup)' $turn
Check ($turn.state -eq 'IDLE') "Conversation cleaned up with CANCEL; still no request created"

# =====================================================================================
# Part 6 - Optional demo data for richer dashboards and screenshots
# =====================================================================================
$seedRefs = @{}
$expectedTotalDelta = 2
if (-not $SkipSeed) {
    Section 'Part 6 - Demo data: additional WEB + TELEGRAM traffic so KPIs are meaningful'

    # 6a. Amina WEB 90000 / 48 -> ACCEPTED
    $seedAmina = Invoke-Api -Method POST -Path '/api/credit/requests' -Token $amina.Token -Body @{ amount = 90000; durationMonths = 48 } -Headers @{ 'Idempotency-Key' = ('seed-amina-web-' + [guid]::NewGuid().ToString('N')) }
    Check ($seedAmina.Status -eq 201) "Amina submitted WEB request $($seedAmina.Body.reference) (90000, 48 months)"
    $seedAminaRef = $seedAmina.Body.reference
    $seedRefs['aminaWebAccepted'] = $seedAminaRef
    $r = Invoke-Api -Method POST -Path "/api/credit/requests/$seedAminaRef/decision" -Token $nadia.Token -Body @{ decision = 'ACCEPTED'; reason = 'Stable salary and existing savings comfortably cover the monthly installment.' }
    Check ($r.Status -eq 200 -and $r.Body.status -eq 'ACCEPTED') "Advisor ACCEPTED $seedAminaRef"

    # 6b. Youssef WEB 20000 / 12 -> REFUSED (policy reason)
    $seedYoussef = Invoke-Api -Method POST -Path '/api/credit/requests' -Token $youssef.Token -Body @{ amount = 20000; durationMonths = 12 } -Headers @{ 'Idempotency-Key' = ('seed-youssef-web-' + [guid]::NewGuid().ToString('N')) }
    Check ($seedYoussef.Status -eq 201) "Youssef submitted WEB request $($seedYoussef.Body.reference) (20000, 12 months)"
    $seedYoussefRef = $seedYoussef.Body.reference
    $seedRefs['youssefWebRefused'] = $seedYoussefRef
    $r = Invoke-Api -Method POST -Path "/api/credit/requests/$seedYoussefRef/decision" -Token $nadia.Token -Body @{ decision = 'REFUSED'; reason = 'Debt-to-income ratio of 47% exceeds the 40% Lumen E-Bank policy ceiling.' }
    Check ($r.Status -eq 200 -and $r.Body.status -eq 'REFUSED') "Advisor REFUSED $seedYoussefRef with a policy reason"

    # 6c. Youssef TELEGRAM 30000 / 30 -> stays PENDING (via MCP)
    $turn = Send-Bot $youssefChat 'APPLY'; Show-BotTurn 'APPLY' $turn
    $turn = Send-Bot $youssefChat '30000'; Show-BotTurn '30000' $turn
    $turn = Send-Bot $youssefChat '30'; Show-BotTurn '30' $turn
    $turn = Send-Bot $youssefChat 'CONFIRM'; Show-BotTurn 'CONFIRM' $turn
    $m = [regex]::Match(($turn.replies -join "`n"), 'LB-CR-[A-Z0-9]{6}')
    Check ($m.Success) "Youssef submitted a second request from Telegram via MCP"
    $seedTgRef = $m.Value
    $seedRefs['youssefTelegramPending'] = $seedTgRef
    $seedTgView = @((Invoke-Api -Path '/api/credit/requests' -Token $youssef.Token).Body) | Where-Object { $_.reference -eq $seedTgRef }
    Check ($seedTgView.status -eq 'PENDING' -and $seedTgView.channel -eq 'TELEGRAM' -and $seedTgView.amount -eq 30000 -and $seedTgView.durationMonths -eq 30) "Telegram request $seedTgRef is PENDING on channel TELEGRAM and now waits in the advisor queue"

    $expectedTotalDelta = 6

    # Final dashboard assertions.
    $finalDash = Wait-Until -TimeoutSeconds 40 -What 'final dashboard projection' -Probe {
        $r = Invoke-Api -Path '/api/insights/dashboard' -Token $nadia.Token
        if ($r.Status -eq 200 -and $r.Body.total -ge ($baseDash.total + 6) -and $r.Body.processed -ge ($baseDash.processed + 3)) { return $r.Body }
        return $null
    }
    Log ("    FINAL DASHBOARD: total=$($finalDash.total) pending=$($finalDash.pending) accepted=$($finalDash.accepted) refused=$($finalDash.refused) processed=$($finalDash.processed) avgDecisionDelaySeconds=$($finalDash.averageDecisionDelaySeconds)") 'White'
    Log ("    byChannel      : WEB total=$($finalDash.byChannel.WEB.total) pending=$($finalDash.byChannel.WEB.pending) accepted=$($finalDash.byChannel.WEB.accepted) refused=$($finalDash.byChannel.WEB.refused) | TELEGRAM total=$($finalDash.byChannel.TELEGRAM.total) pending=$($finalDash.byChannel.TELEGRAM.pending) accepted=$($finalDash.byChannel.TELEGRAM.accepted) refused=$($finalDash.byChannel.TELEGRAM.refused)") 'White'
    Check ($finalDash.pending -eq ($baseDash.pending + 3) -and $finalDash.accepted -eq ($baseDash.accepted + 2) -and $finalDash.refused -eq ($baseDash.refused + 1)) "KPI totals match seeded traffic: pending +3, accepted +2, refused +1"
    Check ($finalDash.processed -eq ($finalDash.accepted + $finalDash.refused)) "processed == accepted + refused ($($finalDash.processed))"
    Check ($finalDash.byChannel.TELEGRAM.total -eq ($baseTgTotal + 2) -and $finalDash.byChannel.TELEGRAM.pending -eq ($baseDash.byChannel.TELEGRAM.pending + 1) -and $finalDash.byChannel.TELEGRAM.accepted -eq ($baseDash.byChannel.TELEGRAM.accepted + 1)) "Telegram channel metrics: +2 created, +1 accepted, +1 pending"
    Check ($finalDash.byChannel.WEB.total -eq ($baseWebTotal + 4)) "WEB channel metrics: 4 new requests created"
    Check ($null -ne $finalDash.averageDecisionDelaySeconds) "Average deposit-to-decision delay over $($finalDash.processed) processed request(s): $($finalDash.averageDecisionDelaySeconds) s"
    Check ($finalDash.projection.duplicateEventsIgnored -ge $baseDash.projection.duplicateEventsIgnored) "Projection diagnostic counter present: duplicateEventsIgnored=$($finalDash.projection.duplicateEventsIgnored)"

    # Notifications for the seeded decisions.
    $aminaFinalNotifs = Wait-Until -TimeoutSeconds 40 -What 'Amina seeded acceptance notification' -Probe {
        $r = Invoke-Api -Path '/api/notifications' -Token $amina.Token
        if ($r.Status -eq 200 -and @($r.Body | Where-Object { $_.reference -eq $seedAminaRef }).Count -ge 1) { return $r.Body }
        return $null
    }
    $yFinalNotifs = Wait-Until -TimeoutSeconds 40 -What 'Youssef refusal notification' -Probe {
        $r = Invoke-Api -Path '/api/notifications' -Token $youssef.Token
        if ($r.Status -eq 200 -and @($r.Body | Where-Object { $_.reference -eq $seedYoussefRef }).Count -ge 1) { return $r.Body }
        return $null
    }
    Check (@($aminaFinalNotifs | Where-Object { $_.reference -eq $tgRef }).Count -eq 1) "Amina still has exactly one notification for $tgRef (deduplicated)"
    Check (@($aminaFinalNotifs | Where-Object { $_.reference -eq $seedAminaRef -and $_.decision -eq 'ACCEPTED' }).Count -eq 1) "Amina notified of the seeded ACCEPTED decision"
    Check (@($yFinalNotifs | Where-Object { $_.reference -eq $seedYoussefRef -and $_.decision -eq 'REFUSED' }).Count -eq 1) "Youssef notified of the REFUSED decision"
    Check (@($yFinalNotifs | Where-Object { $_.reference -eq $seedTgRef }).Count -eq 0) "No notification is produced for a pending request ($seedTgRef)"

    $unreadAmina = (Invoke-Api -Path '/api/notifications/unread-count' -Token $amina.Token).Body.count
    $unreadYoussef = (Invoke-Api -Path '/api/notifications/unread-count' -Token $youssef.Token).Body.count
    Log ("    unread counts: amina=$unreadAmina youssef=$unreadYoussef") 'DarkGray'
    Check ($unreadAmina -ge 2 -and $unreadYoussef -ge 1) "Unread counters reflect the new notifications (Amina=$unreadAmina, Youssef=$unreadYoussef)"

    # Period filter checks.
    $nowIso = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
    $fromIso = (Add-Utc -1).ToString('yyyy-MM-ddTHH:mm:ssZ')
    $toIso = (Add-Utc 1).ToString('yyyy-MM-ddTHH:mm:ssZ')
    $window = (Invoke-Api -Path "/api/insights/dashboard?from=$(Uri-Escape $fromIso)&to=$(Uri-Escape $toIso)" -Token $nadia.Token).Body
    Check ($window.total -eq $finalDash.total) "Period filter [-1h, +1h] includes all $($finalDash.total) requests deposited in the window"
    $futureFrom = (Add-Utc 24).ToString('yyyy-MM-ddTHH:mm:ssZ')
    $futureTo = (Add-Utc 48).ToString('yyyy-MM-ddTHH:mm:ssZ')
    $empty = (Invoke-Api -Path "/api/insights/dashboard?from=$(Uri-Escape $futureFrom)&to=$(Uri-Escape $futureTo)" -Token $nadia.Token).Body
    Check ($empty.total -eq 0 -and $empty.pending -eq 0 -and $empty.accepted -eq 0 -and $empty.refused -eq 0 -and $null -eq $empty.averageDecisionDelaySeconds) "Period filter [+24h, +48h] returns an empty dashboard (total=0, average delay=null)"
    Log ("    window dashboard sample: total=$($window.total) avgDecisionDelaySeconds=$($window.averageDecisionDelaySeconds)") 'DarkGray'
}

# =====================================================================================
# Evidence summary
# =====================================================================================
Section 'Summary'

$summary = [ordered]@{
    generatedAt              = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
    gateway                  = $Gateway
    keycloak                 = $Keycloak
    checksPassed             = $script:Pass
    amina                    = [ordered]@{
        username      = 'amina.client'
        sub           = $amina.Claims.sub
        sandboxChatId = $aminaChat
        webReference  = $webRef
        telegramReference = $tgRef
        seededWebAccepted = $seedRefs['aminaWebAccepted']
    }
    youssef                  = [ordered]@{
        username      = 'youssef.client'
        sub           = $youssef.Claims.sub
        sandboxChatId = $youssefChat
        webPendingReference = $youssefPendingRef
        seededWebRefused    = $seedRefs['youssefWebRefused']
        seededTelegramPending = $seedRefs['youssefTelegramPending']
    }
    advisor                  = 'nadia.advisor'
    telegramDecision         = [ordered]@{
        reference    = $tgRef
        decision     = 'ACCEPTED'
        reason       = $acceptReason
        notificationId = $notification.id
        eventIdCreated = $tgCreatedEvent.eventId
        eventIdDecided = $tgDecidedEvent.eventId
    }
    aminaWebEventId          = $webCreatedEvent.eventId
    kafkaTopic               = $projStatus.topic
    kafkaConsumerGroups      = [ordered]@{ notification = 'lumen-notification-service'; insight = $projStatus.consumerGroup }
    dashboardAfterDecision   = [ordered]@{
        total = $dashAfterDecision.total; pending = $dashAfterDecision.pending; accepted = $dashAfterDecision.accepted; refused = $dashAfterDecision.refused
        processed = $dashAfterDecision.processed; averageDecisionDelaySeconds = $dashAfterDecision.averageDecisionDelaySeconds
    }
}

Log ("ALL CHECKS PASSED - $($script:Pass) assertions")
Log ''
Log 'References'
Log ("  Amina   WEB pending   : $webRef")
Log ("  Amina   TELEGRAM      : $tgRef  (ACCEPTED by nadia.advisor, reason: $acceptReason)")
Log ("  Youssef WEB pending   : $youssefPendingRef")
if (-not $SkipSeed) {
    Log ("  Amina   WEB accepted  : $($seedRefs['aminaWebAccepted'])")
    Log ("  Youssef WEB refused   : $($seedRefs['youssefWebRefused'])")
    Log ("  Youssef TELEGRAM      : $($seedRefs['youssefTelegramPending'])  (PENDING)")
}
Log ''
Log 'Kafka events captured for replay checks'
Log ("  $tgRef  CREATED  eventId=$($tgCreatedEvent.eventId)  kafkaKey=$($tgCreatedEvent.kafkaKey)")
Log ("  $tgRef  DECIDED  eventId=$($tgDecidedEvent.eventId)  kafkaKey=$($tgDecidedEvent.kafkaKey)")
Log ("  $webRef  CREATED  eventId=$($webCreatedEvent.eventId)  kafkaKey=$($webCreatedEvent.kafkaKey)")

$evidenceDir = Split-Path -Parent $EvidencePath
if (-not (Test-Path $evidenceDir)) { New-Item -ItemType Directory -Force -Path $evidenceDir | Out-Null }
[IO.File]::WriteAllLines((Resolve-Path -LiteralPath $evidenceDir).Path + '\' + (Split-Path -Leaf $EvidencePath), $script:LogLines, (New-Object System.Text.UTF8Encoding($false)))

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[IO.File]::WriteAllText($RefsPath, ($summary | ConvertTo-Json -Depth 8), $utf8NoBom)

$transcriptPath = Join-Path (Split-Path -Parent $RefsPath) 'telegram-transcript.json'
[IO.File]::WriteAllText($transcriptPath, ([ordered]@{ generatedAt = $summary.generatedAt; turns = $script:Transcript } | ConvertTo-Json -Depth 8), $utf8NoBom)

Log ''
Log ("Evidence written to $((Resolve-Path $EvidencePath).Path)") 'DarkGray'
Log ("References written to $((Resolve-Path $RefsPath).Path)") 'DarkGray'
Log ("Telegram transcript written to $((Resolve-Path $transcriptPath).Path)") 'DarkGray'
