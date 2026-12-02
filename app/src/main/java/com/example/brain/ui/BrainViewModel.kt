package com.example.brain.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.brain.BrainContainer
import com.example.brain.core.ImportResult
import com.example.brain.core.auth.VaultCrypto
import com.example.brain.core.event.BrainEvent
import com.example.brain.core.model.AccessLimits
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.AccessProtocol
import com.example.brain.core.model.AgentPersona
import com.example.brain.core.model.AgentRecord
import com.example.brain.core.model.ApprovalStatus
import com.example.brain.core.model.AttachmentKind
import com.example.brain.core.model.AuditLogEntry
import com.example.brain.core.model.BindMode
import com.example.brain.core.model.ConflictRecord
import com.example.brain.core.model.ConflictStatus
import com.example.brain.core.model.CreatedProfileResult
import com.example.brain.core.model.DuplicateCandidate
import com.example.brain.core.model.EntityRelationship
import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.HybridSearchResult
import com.example.brain.core.model.KnowledgeAttachment
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.NetworkDiagnosticsInfo
import com.example.brain.core.model.NetworkMethod
import com.example.brain.core.model.PendingApproval
import com.example.brain.core.model.Permission
import com.example.brain.core.model.PermissionPreset
import com.example.brain.core.model.PluginDescriptor
import com.example.brain.core.model.PluginKind
import com.example.brain.core.model.ProfileStatus
import com.example.brain.core.model.Project
import com.example.brain.core.model.RecordVersion
import com.example.brain.core.model.ScopeRestriction
import com.example.brain.core.model.ServerConfig
import com.example.brain.core.model.ServerRuntimeState
import com.example.brain.core.model.SessionCheckpoint
import com.example.brain.intelligence.DetailLevel
import com.example.brain.intelligence.NeedleSearchPackage
import com.example.brain.intelligence.TokenEfficientRetrievalEngine
import com.example.brain.intelligence.TokenSavingsSnapshot
import com.example.brain.intelligence.TokenSavingsTracker
import com.example.brain.protocol.ContinuityBootstrapBuilder
import com.example.brain.protocol.NetworkDiagnostics
import java.util.UUID
import com.example.brain.service.McpServerService
import com.example.brain.storage.AttachmentBlobStore
import com.example.brain.storage.RestoreSummary
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class SecurityCheckResult(
    val name: String,
    val passed: Boolean,
    val detail: String
)

data class LiveEventItem(
    val id: String,
    val badge: String,
    val title: String,
    val detail: String,
    val severity: String, // "info", "continuity", "success", "alert"
    val timestamp: Long
)

data class PublicEndpointProbeState(
    val isChecking: Boolean = false,
    val reachable: Boolean? = null,
    val latencyMs: Long? = null,
    val testedUrl: String = "",
    val message: String = ""
)

class BrainViewModel(
    private val container: BrainContainer
) : ViewModel() {

    private val repo = container.repository
    private val context: Context = container.appContext

    val projects: StateFlow<List<Project>> = repo.projects
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val records: StateFlow<List<KnowledgeRecord>> = repo.records
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val relationships: StateFlow<List<EntityRelationship>> = repo.relationships
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val accessProfiles: StateFlow<List<AccessProfile>> = repo.accessProfiles
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val agents: StateFlow<List<AgentRecord>> = repo.agents
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val auditLogs: StateFlow<List<AuditLogEntry>> = repo.auditLogs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val conflicts: StateFlow<List<ConflictRecord>> = repo.conflicts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val plugins: StateFlow<List<PluginDescriptor>> = repo.plugins
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val pendingApprovals: StateFlow<List<PendingApproval>> = repo.pendingApprovals
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val personas: StateFlow<List<AgentPersona>> = repo.personas
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val checkpoints: StateFlow<List<SessionCheckpoint>> = repo.checkpoints
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val attachments: StateFlow<List<KnowledgeAttachment>> = repo.attachments
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val serverConfig: StateFlow<ServerConfig> = container.settingsStore.configFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ServerConfig())
    val serverState: StateFlow<ServerRuntimeState> = container.mcpServer.state

    private val _networkDiagnostics = MutableStateFlow(NetworkDiagnostics.inspect(context))
    val networkDiagnostics: StateFlow<NetworkDiagnosticsInfo> = _networkDiagnostics.asStateFlow()

    private val _searchResults = MutableStateFlow<List<HybridSearchResult>>(emptyList())
    val searchResults: StateFlow<List<HybridSearchResult>> = _searchResults.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _oneTimeTokenResult = MutableStateFlow<CreatedProfileResult?>(null)
    val oneTimeTokenResult: StateFlow<CreatedProfileResult?> = _oneTimeTokenResult.asStateFlow()

    private val _securitySelfTest = MutableStateFlow<List<SecurityCheckResult>>(emptyList())
    val securitySelfTest: StateFlow<List<SecurityCheckResult>> = _securitySelfTest.asStateFlow()

    private val _isRunningSelfTest = MutableStateFlow(false)
    val isRunningSelfTest: StateFlow<Boolean> = _isRunningSelfTest.asStateFlow()

    private val _lastRestoreSummary = MutableStateFlow<RestoreSummary?>(null)
    val lastRestoreSummary: StateFlow<RestoreSummary?> = _lastRestoreSummary.asStateFlow()

    private val _lastBackupPreview = MutableStateFlow<String?>(null)
    val lastBackupPreview: StateFlow<String?> = _lastBackupPreview.asStateFlow()

    private val _lastImportResult = MutableStateFlow<ImportResult?>(null)
    val lastImportResult: StateFlow<ImportResult?> = _lastImportResult.asStateFlow()

    private val _duplicateCandidates = MutableStateFlow<List<DuplicateCandidate>>(emptyList())
    val duplicateCandidates: StateFlow<List<DuplicateCandidate>> = _duplicateCandidates.asStateFlow()

    private val _pluginProbeStatus = MutableStateFlow<Map<String, String>>(emptyMap())
    val pluginProbeStatus: StateFlow<Map<String, String>> = _pluginProbeStatus.asStateFlow()

    private val _liveEvents = MutableStateFlow<List<LiveEventItem>>(emptyList())
    val liveEvents: StateFlow<List<LiveEventItem>> = _liveEvents.asStateFlow()

    private val _activeSseStreams = MutableStateFlow(0)
    val activeSseStreams: StateFlow<Int> = _activeSseStreams.asStateFlow()

    private val _publicEndpointProbe = MutableStateFlow(PublicEndpointProbeState())
    val publicEndpointProbe: StateFlow<PublicEndpointProbeState> = _publicEndpointProbe.asStateFlow()

    val tokenSavings: StateFlow<TokenSavingsSnapshot> = TokenSavingsTracker.snapshot

    private val _needleSearchPackage = MutableStateFlow<NeedleSearchPackage?>(null)
    val needleSearchPackage: StateFlow<NeedleSearchPackage?> = _needleSearchPackage.asStateFlow()

    init {
        viewModelScope.launch {
            repo.ensureInitialized()
            refreshNetworkDiagnostics()
        }
        viewModelScope.launch {
            container.settingsStore.configFlow.collect { cfg ->
                container.mcpServer.configureProtocols(cfg.mcpEnabled, cfg.restApiEnabled)
            }
        }
        viewModelScope.launch {
            container.eventBus.events.collect { event ->
                val item = when (event) {
                    is BrainEvent.ContinuityUpdated -> LiveEventItem(
                        id = UUID.randomUUID().toString(),
                        badge = if (event.kind == "persona") "CHARACTER" else "HANDOFF",
                        title = "${event.actor} updated ${event.kind}",
                        detail = "${event.summary} (project: ${event.projectId})",
                        severity = "continuity",
                        timestamp = event.timestamp
                    )
                    is BrainEvent.KnowledgeMutated -> LiveEventItem(
                        id = UUID.randomUUID().toString(),
                        badge = event.operation.uppercase(),
                        title = "${event.actor} → ${event.title}",
                        detail = "Knowledge graph updated in project '${event.projectId}'",
                        severity = "success",
                        timestamp = event.timestamp
                    )
                    is BrainEvent.SseClientChanged -> {
                        _activeSseStreams.value = event.activeStreams
                        LiveEventItem(
                            id = UUID.randomUUID().toString(),
                            badge = "${event.protocol} SSE",
                            title = "${event.agentName} ${if (event.connected) "subscribed" else "disconnected"}",
                            detail = "${event.activeStreams} active real-time stream(s)",
                            severity = "info",
                            timestamp = event.timestamp
                        )
                    }
                    is BrainEvent.ToolInvoked -> LiveEventItem(
                        id = UUID.randomUUID().toString(),
                        badge = if (event.allowed) "TOOL" else "DENIED",
                        title = "${event.agentName} → ${event.toolName}",
                        detail = if (event.allowed) "Authorized execution" else "Blocked by zero-trust policy",
                        severity = if (event.allowed) "info" else "alert",
                        timestamp = event.timestamp
                    )
                    is BrainEvent.SecurityAlert -> LiveEventItem(
                        id = UUID.randomUUID().toString(),
                        badge = "SECURITY",
                        title = event.title,
                        detail = event.detail,
                        severity = "alert",
                        timestamp = event.timestamp
                    )
                    is BrainEvent.ServerStateChanged -> LiveEventItem(
                        id = UUID.randomUUID().toString(),
                        badge = if (event.running) "ONLINE" else "OFFLINE",
                        title = if (event.running) "Host server started" else "Host server stopped",
                        detail = event.endpoint.ifBlank { "Idle" },
                        severity = if (event.running) "success" else "info",
                        timestamp = event.timestamp
                    )
                }
                _liveEvents.value = (listOf(item) + _liveEvents.value).take(50)
            }
        }
    }

    fun clearBanner() {
        _statusBanner.value = null
    }

    fun dismissOneTimeToken() {
        _oneTimeTokenResult.value = null
    }

    fun refreshNetworkDiagnostics() {
        _networkDiagnostics.value = NetworkDiagnostics.inspect(context)
    }

    fun startServer() {
        val cfg = serverConfig.value
        container.mcpServer.configureProtocols(cfg.mcpEnabled, cfg.restApiEnabled)
        val host = when (cfg.bindMode) {
            BindMode.LOOPBACK -> "127.0.0.1"
            BindMode.LAN, BindMode.TAILSCALE -> "0.0.0.0"
        }
        runCatching {
            McpServerService.start(context, host, cfg.port)
            _statusBanner.value = "Brain server starting on $host:${cfg.port}"
        }.onFailure { err ->
            runCatching {
                container.mcpServer.start(host, cfg.port)
                _statusBanner.value = "Brain server active on $host:${cfg.port}"
            }.onFailure { inner ->
                _statusBanner.value = "Server start failed: ${inner.message ?: err.message}"
            }
        }
    }

    fun stopServer() {
        runCatching { McpServerService.stop(context) }
        container.mcpServer.stop()
        _statusBanner.value = "Server stopped"
    }

    fun updateServerConfig(config: ServerConfig) {
        viewModelScope.launch {
            container.settingsStore.updateConfig(config)
            container.mcpServer.configureProtocols(config.mcpEnabled, config.restApiEnabled)
            _statusBanner.value = "Host configuration saved"
        }
    }

    /**
     * One-tap phone preparation for Tailscale Funnel or Cloudflare Tunnel:
     * configures bind mode, ensures at least one protocol is enabled, and starts/rebinds the host.
     */
    fun prepareHostForTunnel(requiredBindMode: BindMode) {
        viewModelScope.launch {
            val current = serverConfig.value
            val updated = current.copy(
                bindMode = requiredBindMode,
                mcpEnabled = if (!current.mcpEnabled && !current.restApiEnabled) true else current.mcpEnabled,
                restApiEnabled = if (!current.mcpEnabled && !current.restApiEnabled) true else current.restApiEnabled
            )
            container.settingsStore.updateConfig(updated)
            container.mcpServer.configureProtocols(updated.mcpEnabled, updated.restApiEnabled)

            val desiredHost = requiredBindMode.bindHost
            val stateNow = serverState.value
            val needsRestart = !stateNow.isRunning ||
                stateNow.port != updated.port ||
                (requiredBindMode != BindMode.LOOPBACK && stateNow.boundAddress == "127.0.0.1")

            if (needsRestart) {
                if (stateNow.isRunning) {
                    runCatching { McpServerService.stop(context) }
                    container.mcpServer.stop()
                }
                runCatching {
                    McpServerService.start(context, desiredHost, updated.port)
                }.onFailure {
                    runCatching { container.mcpServer.start(desiredHost, updated.port) }
                }
            }
            refreshNetworkDiagnostics()
            _statusBanner.value = "Phone ready on ${requiredBindMode.label} (port ${updated.port})"
        }
    }

    /**
     * Saves the public HTTPS tunnel URL and performs a live /health reachability verification.
     */
    fun saveAndTestPublicUrl(rawUrl: String) {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isBlank()) {
            _publicEndpointProbe.value = PublicEndpointProbeState(
                reachable = false,
                message = "Paste your https:// Tailscale Funnel or Cloudflare Tunnel URL first."
            )
            return
        }
        val normalized = if (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
        if (!normalized.startsWith("https://", ignoreCase = true)) {
            _publicEndpointProbe.value = PublicEndpointProbeState(
                reachable = false,
                testedUrl = normalized,
                message = "Public links must use https:// (TLS). Never expose cleartext http:// directly."
            )
            _statusBanner.value = "Public URL must start with https://"
            return
        }

        viewModelScope.launch {
            val updated = serverConfig.value.copy(publicProxyBaseUrl = normalized)
            container.settingsStore.updateConfig(updated)
            _publicEndpointProbe.value = PublicEndpointProbeState(
                isChecking = true,
                testedUrl = normalized,
                message = "Testing live HTTPS reachability to $normalized/health..."
            )

            val probe = withContext(Dispatchers.IO) {
                val client = OkHttpClient.Builder()
                    .connectTimeout(6, TimeUnit.SECONDS)
                    .readTimeout(8, TimeUnit.SECONDS)
                    .build()
                val startNs = System.nanoTime()
                runCatching {
                    val req = Request.Builder()
                        .url("$normalized/health")
                        .get()
                        .header("Accept", "application/json")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                        val body = resp.body?.string().orEmpty()
                        val isBrain = body.contains("\"service\":\"brain\"", ignoreCase = true) ||
                            body.contains("BRAIN", ignoreCase = true)
                        if (resp.isSuccessful && isBrain) {
                            PublicEndpointProbeState(
                                isChecking = false,
                                reachable = true,
                                latencyMs = latencyMs,
                                testedUrl = normalized,
                                message = "Brain is live on the internet ($latencyMs ms). Ready for Claude, ChatGPT, Gemini, or OpenCode!"
                            )
                        } else if (resp.isSuccessful) {
                            PublicEndpointProbeState(
                                isChecking = false,
                                reachable = false,
                                latencyMs = latencyMs,
                                testedUrl = normalized,
                                message = "Reached $normalized (HTTP ${resp.code}), but response wasn't Brain /health. Check tunnel target port (${updated.port})."
                            )
                        } else {
                            PublicEndpointProbeState(
                                isChecking = false,
                                reachable = false,
                                latencyMs = latencyMs,
                                testedUrl = normalized,
                                message = "Tunnel returned HTTP ${resp.code}. Make sure Brain Server is started on port ${updated.port} and tunnel target matches."
                            )
                        }
                    }
                }.getOrElse { err ->
                    PublicEndpointProbeState(
                        isChecking = false,
                        reachable = false,
                        testedUrl = normalized,
                        message = "Could not reach $normalized (${err.message ?: "connection failed"}). Confirm the tunnel command is running."
                    )
                }
            }

            _publicEndpointProbe.value = probe
            _statusBanner.value = if (probe.reachable == true) {
                "Public HTTPS link verified live (${probe.latencyMs} ms)"
            } else {
                "Public URL saved — tunnel not reachable yet"
            }
        }
    }

    fun createProject(name: String, description: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val proj = repo.createProject(name, description)
            _statusBanner.value = "Project '${proj.name}' created"
        }
    }

    fun saveRecord(
        existingId: String?,
        projectId: String,
        folder: String,
        category: String,
        title: String,
        content: String,
        type: KnowledgeType,
        epistemicStatus: EpistemicStatus,
        source: String,
        confidence: Float,
        tagsCsv: String,
        changeSummary: String
    ) {
        viewModelScope.launch {
            val tags = tagsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
            val (saved, detectedConflicts) = repo.saveKnowledgeRecord(
                existingId = existingId,
                projectId = projectId,
                folder = folder,
                category = category,
                title = title,
                content = content,
                type = type,
                epistemicStatus = epistemicStatus,
                source = source,
                originatingAgent = "local-user",
                confidence = confidence,
                tags = tags,
                changeSummary = changeSummary.ifBlank { if (existingId == null) "Created record" else "Edited record" }
            )
            _statusBanner.value = if (detectedConflicts.isNotEmpty()) {
                "Saved '${saved.title}' (v${saved.version}) — ${detectedConflicts.size} conflict(s) flagged for review"
            } else {
                "Saved '${saved.title}' (v${saved.version})"
            }
        }
    }

    fun deleteRecord(recordId: String) {
        viewModelScope.launch {
            repo.deleteKnowledgeRecord(recordId)
            _statusBanner.value = "Knowledge record deleted"
        }
    }

    fun linkRecords(sourceId: String, targetId: String, relationType: String) {
        if (sourceId.isBlank() || targetId.isBlank() || sourceId == targetId) return
        viewModelScope.launch {
            repo.linkEntities(sourceId, targetId, relationType)
            _statusBanner.value = "Linked entities via '$relationType'"
        }
    }

    fun savePersona(
        existingId: String?,
        name: String,
        role: String,
        traitsCsv: String,
        style: String,
        valuesLines: String,
        relationship: String,
        directive: String,
        projectId: String,
        makeActive: Boolean
    ) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) {
            _statusBanner.value = "Character name is required"
            return
        }
        val traits = traitsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
        val values = valuesLines.lines().map { it.trim() }.filter { it.isNotBlank() }
        val isFirst = personas.value.isEmpty()
        viewModelScope.launch {
            val saved = repo.savePersona(
                AgentPersona(
                    id = existingId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
                    name = cleanName,
                    role = role.trim(),
                    personalityTraits = traits,
                    communicationStyle = style.trim(),
                    coreValues = values,
                    userRelationship = relationship.trim(),
                    systemPromptDirective = directive.trim(),
                    projectId = projectId.ifBlank { "default" },
                    isActive = makeActive || isFirst,
                    updatedAt = System.currentTimeMillis()
                )
            )
            if (makeActive || isFirst) {
                repo.setActivePersona(saved.id)
            }
            _statusBanner.value = "Saved AI character '${saved.name}'"
        }
    }

    fun activatePersona(id: String) {
        viewModelScope.launch {
            repo.setActivePersona(id)
            val name = personas.value.firstOrNull { it.id == id }?.name ?: "character"
            _statusBanner.value = "'$name' is now your active AI companion"
        }
    }

    fun deletePersona(id: String) {
        viewModelScope.launch {
            repo.deletePersona(id)
            _statusBanner.value = "AI character removed"
        }
    }

    fun saveCheckpoint(
        llmSource: String,
        sessionTitle: String,
        summary: String,
        goalsLines: String,
        threadsLines: String,
        emotionalContext: String,
        projectId: String
    ) {
        val cleanTitle = sessionTitle.trim()
        val cleanSummary = summary.trim()
        if (cleanTitle.isBlank() || cleanSummary.isBlank()) {
            _statusBanner.value = "Session title and summary are required"
            return
        }
        val goals = goalsLines.lines().map { it.trim() }.filter { it.isNotBlank() }
        val threads = threadsLines.lines().map { it.trim() }.filter { it.isNotBlank() }
        val activePersonaId = personas.value.firstOrNull { it.isActive }?.id
        viewModelScope.launch {
            val cp = repo.saveSessionCheckpoint(
                SessionCheckpoint(
                    id = UUID.randomUUID().toString(),
                    projectId = projectId.ifBlank { "default" },
                    personaId = activePersonaId,
                    llmSource = llmSource.trim().ifBlank { "Manual" },
                    sessionTitle = cleanTitle,
                    summary = cleanSummary,
                    activeGoals = goals,
                    openThreads = threads,
                    emotionalContext = emotionalContext.trim(),
                    createdAt = System.currentTimeMillis()
                )
            )
            _statusBanner.value = "Saved handoff checkpoint '${cp.sessionTitle}'"
        }
    }

    fun deleteCheckpoint(id: String) {
        viewModelScope.launch {
            repo.deleteSessionCheckpoint(id)
            _statusBanner.value = "Handoff checkpoint deleted"
        }
    }

    fun buildUniversalWakeUpCharter(): String {
        val activePersona = personas.value.firstOrNull { it.isActive } ?: personas.value.firstOrNull()
        val latestCheckpoints = checkpoints.value.take(5)
        val pinnedIds = latestCheckpoints.flatMap { it.keyRecordIds }.toSet()
        val coreMemories = records.value
            .sortedWith(
                compareByDescending<KnowledgeRecord> { it.id in pinnedIds }
                    .thenByDescending { it.epistemicStatus == EpistemicStatus.INSTRUCTION }
                    .thenByDescending { it.type == KnowledgeType.DECISION || it.type == KnowledgeType.MEMORY }
                    .thenByDescending { it.confidence }
                    .thenByDescending { it.updatedAt }
            )
            .take(12)
        val diag = networkDiagnostics.value
        val host = diag.tailscaleAddress ?: diag.lanAddresses.firstOrNull() ?: "127.0.0.1"
        val port = serverState.value.port
        val serverHint = "http://$host:$port (MCP: /mcp | REST Bootstrap: /api/v1/bootstrap.md)"
        return ContinuityBootstrapBuilder.renderWakeUpCharter(
            persona = activePersona,
            checkpoints = latestCheckpoints,
            coreMemories = coreMemories,
            projects = projects.value,
            serverHint = serverHint
        )
    }

    fun notifyCopied(label: String) {
        _statusBanner.value = "Copied $label to clipboard"
    }

    fun observeRecordVersions(recordId: String): Flow<List<RecordVersion>> =
        repo.observeVersions(recordId)

    fun runHybridSearch(
        query: String,
        projectId: String? = null,
        type: KnowledgeType? = null,
        semanticEnabled: Boolean = true,
        detail: DetailLevel = DetailLevel.SNIPPET,
        maxTokens: Int? = 800
    ) {
        viewModelScope.launch {
            val hits = repo.hybridSearch(
                query = query,
                projectId = projectId,
                type = type,
                semanticEnabled = semanticEnabled,
                limit = 30
            )
            _searchResults.value = hits
            _needleSearchPackage.value = TokenEfficientRetrievalEngine.packResults(
                query = query,
                results = hits,
                detail = detail,
                maxTokens = maxTokens,
                recordTelemetry = false
            )
        }
    }

    fun runConsolidation() {
        viewModelScope.launch {
            val summary = repo.runConsolidation()
            _statusBanner.value = "Consolidated brief saved: ${summary.title}"
        }
    }

    fun scanConflicts() {
        viewModelScope.launch {
            val found = repo.scanAllConflicts()
            _statusBanner.value = if (found.isEmpty()) {
                "Conflict scan complete — no new contradictions detected"
            } else {
                "Detected ${found.size} potential contradiction(s)"
            }
        }
    }

    fun resolveConflict(conflictId: String, status: ConflictStatus) {
        viewModelScope.launch {
            repo.resolveConflict(conflictId, status)
            _statusBanner.value = "Conflict marked as ${status.label}"
        }
    }

    fun createAccessProfile(
        agentName: String,
        preset: PermissionPreset,
        networkMethod: NetworkMethod,
        allowedProtocol: AccessProtocol,
        permissions: Set<Permission>,
        scope: ScopeRestriction,
        limits: AccessLimits,
        expiresAt: Long?,
        onCreated: (CreatedProfileResult) -> Unit
    ) {
        viewModelScope.launch {
            val result = repo.createAccessProfile(
                agentName = agentName,
                preset = preset,
                networkMethod = networkMethod,
                permissions = permissions,
                scope = scope,
                limits = limits,
                expiresAt = expiresAt,
                allowedProtocol = allowedProtocol
            )
            _oneTimeTokenResult.value = result
            onCreated(result)
        }
    }

    fun updateAccessProfile(profile: AccessProfile) {
        viewModelScope.launch {
            repo.updateAccessProfile(profile)
            _statusBanner.value = "Updated permissions for ${profile.agentName}"
        }
    }

    fun setProfileStatus(id: String, status: ProfileStatus) {
        viewModelScope.launch {
            repo.setProfileStatus(id, status)
            if (status == ProfileStatus.REVOKED) {
                container.authEngine.clearRateLimits(id)
            }
            _statusBanner.value = "Profile ${status.label.lowercase()}"
        }
    }

    fun rotateToken(id: String) {
        viewModelScope.launch {
            val rotated = repo.rotateProfileToken(id)
            if (rotated != null) {
                _oneTimeTokenResult.value = rotated
                _statusBanner.value = "Token rotated — reveal and copy once"
            }
        }
    }

    fun setPluginEnabled(id: String, enabled: Boolean) {
        viewModelScope.launch {
            repo.setPluginEnabled(id, enabled)
        }
    }

    fun resolveApproval(id: String, approve: Boolean) {
        viewModelScope.launch {
            val resolved = repo.resolveApproval(id, approve)
            _statusBanner.value = when (resolved?.status) {
                ApprovalStatus.APPROVED -> "Approved and executed destructive action on '${resolved.targetRecordTitle}'"
                ApprovalStatus.REJECTED -> "Rejected destructive request on '${resolved.targetRecordTitle}'"
                else -> "Approval request already resolved or missing"
            }
        }
    }

    fun extractAtomicMemories(recordId: String) {
        viewModelScope.launch {
            val extracted = repo.extractAtomicMemories(recordId, actor = "local-user")
            _statusBanner.value = if (extracted.isEmpty()) {
                "No additional atomic statements found to extract"
            } else {
                "Extracted ${extracted.size} atomic memory record(s) linked via 'extracted_from'"
            }
        }
    }

    fun scanDuplicates() {
        viewModelScope.launch {
            val pairs = repo.findDuplicateCandidates()
            _duplicateCandidates.value = pairs
            _statusBanner.value = if (pairs.isEmpty()) {
                "Duplicate scan complete — no near-duplicate records found"
            } else {
                "Found ${pairs.size} near-duplicate candidate pair(s)"
            }
        }
    }

    fun mergeDuplicates(primaryId: String, duplicateId: String) {
        viewModelScope.launch {
            val merged = repo.mergeDuplicates(primaryId, duplicateId, actor = "local-user")
            _duplicateCandidates.value = repo.findDuplicateCandidates()
            _statusBanner.value = if (merged != null) {
                "Merged duplicate into '${merged.title}' (v${merged.version})"
            } else {
                "Unable to merge duplicate records"
            }
        }
    }

    fun registerExternalPlugin(name: String, endpointUrl: String, capabilitiesCsv: String) {
        val cleanName = name.trim()
        val cleanUrl = endpointUrl.trim()
        if (cleanName.isBlank()) {
            _statusBanner.value = "Connector name is required"
            return
        }
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            _statusBanner.value = "Endpoint must start with http:// or https://"
            return
        }
        val caps = capabilitiesCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
            .ifEmpty { listOf("mcp-connector", "http-probe") }
        viewModelScope.launch {
            val descriptor = PluginDescriptor(
                id = "ext-${UUID.randomUUID().toString().take(8)}",
                name = cleanName,
                kind = PluginKind.EXTERNAL_MCP,
                version = "1.0.0",
                enabled = true,
                capabilities = caps,
                endpointOrPath = cleanUrl,
                sandboxPolicy = "Declarative remote HTTP/MCP connector (zero local dynamic code loading)"
            )
            repo.registerPlugin(descriptor)
            _statusBanner.value = "Registered external connector '$cleanName'"
        }
    }

    fun probePluginHealth(plugin: PluginDescriptor) {
        val url = plugin.endpointOrPath
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            _pluginProbeStatus.value = _pluginProbeStatus.value + (plugin.id to "Invalid HTTP(S) endpoint")
            return
        }
        viewModelScope.launch {
            _pluginProbeStatus.value = _pluginProbeStatus.value + (plugin.id to "Probing...")
            val resultText = withContext(Dispatchers.IO) {
                val startMs = System.currentTimeMillis()
                val client = OkHttpClient.Builder()
                    .connectTimeout(3, TimeUnit.SECONDS)
                    .readTimeout(3, TimeUnit.SECONDS)
                    .build()
                val req = Request.Builder().url(url).get().build()
                runCatching {
                    client.newCall(req).execute().use { resp ->
                        val elapsed = System.currentTimeMillis() - startMs
                        "HTTP ${resp.code} (${elapsed}ms)"
                    }
                }.getOrElse { err ->
                    "Unreachable: ${err.message?.take(48) ?: "network error"}"
                }
            }
            _pluginProbeStatus.value = _pluginProbeStatus.value + (plugin.id to resultText)
            _statusBanner.value = "${plugin.name}: $resultText"
        }
    }

    fun generateBackupPreview() {
        viewModelScope.launch {
            val json = repo.exportBackupJson()
            _lastBackupPreview.value = json
            _statusBanner.value = "Generated checksummed snapshot (${json.length} bytes)"
        }
    }

    fun generateMarkdownPreview(projectId: String? = null) {
        viewModelScope.launch {
            val md = repo.exportMarkdownBundle(projectId = projectId)
            _lastBackupPreview.value = md.ifBlank { "(No records to export in selected scope)" }
            _statusBanner.value = "Generated Markdown bundle (${md.length} bytes)"
        }
    }

    fun exportMarkdownToUri(uri: Uri, projectId: String? = null) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val md = repo.exportMarkdownBundle(projectId = projectId)
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(md.toByteArray(Charsets.UTF_8))
                    } ?: error("Unable to open destination file")
                    md.length
                }
            }
            _statusBanner.value = result.fold(
                onSuccess = { "Markdown bundle exported ($it bytes)" },
                onFailure = { "Markdown export failed: ${it.message}" }
            )
        }
    }

    fun importKnowledgeFromUri(uri: Uri, defaultProjectId: String = "default") {
        viewModelScope.launch {
            val importRes = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("Unable to read selected file")
                    val trimmed = raw.trimStart()
                    if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                        repo.importPortableJson(raw, defaultProjectId = defaultProjectId, originatingAgent = "local-import")
                    } else {
                        repo.importMarkdownContent(
                            rawMarkdown = raw,
                            defaultProjectId = defaultProjectId,
                            originatingAgent = "local-import",
                            fallbackTitle = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "Imported Note"
                        )
                    }
                }.getOrElse {
                    ImportResult(false, 0, 0, "File", "Import failed: ${it.message}")
                }
            }
            _lastImportResult.value = importRes
            _statusBanner.value = importRes.message
        }
    }

    fun exportBackupToUri(uri: Uri) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val json = repo.exportBackupJson()
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("Unable to open destination file")
                    json.length
                }
            }
            _statusBanner.value = result.fold(
                onSuccess = { "Backup exported ($it bytes, SHA-256 checksummed)" },
                onFailure = { "Export failed: ${it.message}" }
            )
        }
    }

    fun restoreBackupFromUri(uri: Uri) {
        viewModelScope.launch {
            val summary = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("Unable to read backup file")
                    if (VaultCrypto.isEncryptedVault(raw)) {
                        RestoreSummary(
                            valid = false,
                            projectsRestored = 0,
                            recordsRestored = 0,
                            relationshipsRestored = 0,
                            message = "This file is an encrypted .brainvault. Use 'Decrypt & Restore' and enter your vault passphrase.",
                            wasEncrypted = true
                        )
                    } else {
                        repo.restoreBackupJson(raw)
                    }
                }.getOrElse {
                    RestoreSummary(false, 0, 0, 0, "Read error: ${it.message}")
                }
            }
            _lastRestoreSummary.value = summary
            _statusBanner.value = summary.message
        }
    }

    fun exportEncryptedVaultToUri(uri: Uri, passphrase: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val encrypted = repo.exportEncryptedVault(passphrase)
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(encrypted.toByteArray(Charsets.UTF_8))
                    } ?: error("Unable to open destination file")
                    encrypted.length
                }
            }
            _statusBanner.value = result.fold(
                onSuccess = { "Encrypted Brain Vault exported ($it bytes, AES-256-GCM)" },
                onFailure = { "Encrypted export failed: ${it.message}" }
            )
        }
    }

    fun restoreEncryptedVaultFromUri(uri: Uri, passphrase: String) {
        viewModelScope.launch {
            val summary = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("Unable to read vault file")
                    if (VaultCrypto.isEncryptedVault(raw)) {
                        repo.restoreEncryptedVault(raw, passphrase)
                    } else {
                        repo.restoreBackupJson(raw)
                    }
                }.getOrElse {
                    RestoreSummary(false, 0, 0, 0, "Decrypt error: ${it.message}", wasEncrypted = true)
                }
            }
            _lastRestoreSummary.value = summary
            _statusBanner.value = summary.message
        }
    }

    /**
     * Executes real direct HTTP requests against the embedded MCP Streamable HTTP server
     * to prove deny-by-default authentication, permission isolation, and immediate revocation.
     */
    fun runLiveSecuritySelfTest() {
        viewModelScope.launch {
            _isRunningSelfTest.value = true
            val results = withContext(Dispatchers.IO) {
                val checks = mutableListOf<SecurityCheckResult>()
                val wasRunning = serverState.value.isRunning
                val testPort = if (wasRunning) serverState.value.port else container.mcpServer.start("127.0.0.1", 0)
                val endpoint = "http://127.0.0.1:$testPort/mcp"
                val http = OkHttpClient.Builder()
                    .connectTimeout(3, TimeUnit.SECONDS)
                    .readTimeout(3, TimeUnit.SECONDS)
                    .build()
                val jsonMedia = "application/json; charset=utf-8".toMediaType()

                // 1. Unauthenticated POST /mcp must return 401
                val unauthReq = Request.Builder()
                    .url(endpoint)
                    .post("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toRequestBody(jsonMedia))
                    .build()
                val unauthCode = runCatching { http.newCall(unauthReq).execute().use { it.code } }.getOrDefault(-1)
                checks += SecurityCheckResult(
                    name = "Unauthenticated direct POST /mcp blocked",
                    passed = unauthCode == 401,
                    detail = "HTTP $unauthCode (expected 401 Unauthorized)"
                )

                // 2. Create ephemeral read-only profile and verify write tool is denied (403)
                val probe = repo.createAccessProfile(
                    agentName = "Security Probe",
                    preset = PermissionPreset.READ_ONLY,
                    networkMethod = NetworkMethod.LOCAL_NETWORK,
                    permissions = PermissionPreset.READ_ONLY.defaultPermissions,
                    scope = ScopeRestriction(allowedProjects = setOf("default")),
                    limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
                    expiresAt = System.currentTimeMillis() + 120_000L
                )

                val writeReq = Request.Builder()
                    .url(endpoint)
                    .header("Authorization", "Bearer ${probe.oneTimePlaintextToken}")
                    .post(
                        """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"remember","arguments":{"title":"Probe","content":"Blocked"}}}"""
                            .toRequestBody(jsonMedia)
                    )
                    .build()
                val writeCode = runCatching { http.newCall(writeReq).execute().use { it.code } }.getOrDefault(-1)
                checks += SecurityCheckResult(
                    name = "Read-Only token cannot invoke write tool",
                    passed = writeCode == 403,
                    detail = "HTTP $writeCode (expected 403 Forbidden)"
                )

                // 3. Authorized read tool succeeds (200)
                val readReq = Request.Builder()
                    .url(endpoint)
                    .header("Authorization", "Bearer ${probe.oneTimePlaintextToken}")
                    .post(
                        """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"recall","arguments":{"limit":5}}}"""
                            .toRequestBody(jsonMedia)
                    )
                    .build()
                val readCode = runCatching { http.newCall(readReq).execute().use { it.code } }.getOrDefault(-1)
                checks += SecurityCheckResult(
                    name = "Authorized read-only recall succeeds",
                    passed = readCode == 200,
                    detail = "HTTP $readCode (expected 200 OK)"
                )

                // 4. REST API Key + First-Contact Navigation Guide check
                val restGuideReq = Request.Builder()
                    .url("http://127.0.0.1:$testPort/api/v1/guide")
                    .header("X-API-Key", probe.oneTimePlaintextToken)
                    .get()
                    .build()
                val restGuideRes = runCatching {
                    http.newCall(restGuideReq).execute().use { it.code to (it.body?.string().orEmpty()) }
                }.getOrDefault(-1 to "")
                checks += SecurityCheckResult(
                    name = "REST API X-API-Key + First-Contact Guide works",
                    passed = restGuideRes.first == 200 && restGuideRes.second.contains("recommended_first_contact_workflow"),
                    detail = "HTTP ${restGuideRes.first} (caller-scoped /api/v1/guide delivered)"
                )

                // 5. Revoke token -> immediate 403 rejection on both MCP and REST
                repo.setProfileStatus(probe.profile.id, ProfileStatus.REVOKED)
                val revokedCode = runCatching { http.newCall(readReq).execute().use { it.code } }.getOrDefault(-1)
                val revokedRestCode = runCatching { http.newCall(restGuideReq).execute().use { it.code } }.getOrDefault(-1)
                checks += SecurityCheckResult(
                    name = "Revoked credential immediately blocked on MCP & REST",
                    passed = revokedCode == 403 && revokedRestCode == 403,
                    detail = "MCP HTTP $revokedCode, REST HTTP $revokedRestCode (expected 403)"
                )

                // 5. Verify plaintext token never appears in audit logs
                val recentLogs = repo.getAuditLogsForProfile(probe.profile.id, 20)
                val tokenLeaked = recentLogs.any {
                    it.reason.contains(probe.oneTimePlaintextToken) || it.actor.contains(probe.oneTimePlaintextToken)
                }
                checks += SecurityCheckResult(
                    name = "Zero plaintext tokens in audit history",
                    passed = !tokenLeaked,
                    detail = if (!tokenLeaked) "Verified across ${recentLogs.size} audit entries" else "Token leak detected"
                )

                if (!wasRunning) container.mcpServer.stop()
                checks
            }
            _securitySelfTest.value = results
            _isRunningSelfTest.value = false
            val passedCount = results.count { it.passed }
            _statusBanner.value = "Security self-test finished: $passedCount/${results.size} checks passed"
        }
    }

    fun observeAttachmentsForRecord(recordId: String): Flow<List<KnowledgeAttachment>> =
        repo.observeAttachmentsForRecord(recordId)

    fun getAttachmentBlobFile(sha256: String): File = repo.getAttachmentBlobFile(sha256)

    fun attachUri(
        uri: Uri,
        kindHint: AttachmentKind,
        projectId: String,
        recordId: String?,
        caption: String
    ) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val mime = context.contentResolver.getType(uri).orEmpty()
                    val displayName = queryDisplayName(uri) ?: "attachment-${System.currentTimeMillis()}"
                    val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                        val max = AttachmentBlobStore.MAX_INPUT_BYTES
                        val buffer = ByteArray(16 * 1024)
                        val out = java.io.ByteArrayOutputStream()
                        var total = 0
                        while (true) {
                            val read = stream.read(buffer)
                            if (read == -1) break
                            total += read
                            if (total > max) {
                                error("File exceeds 20 MB safety ceiling")
                            }
                            out.write(buffer, 0, read)
                        }
                        out.toByteArray()
                    } ?: error("Unable to open selected file")

                    repo.saveAttachment(
                        rawBytes = bytes,
                        fileName = displayName,
                        originalMimeType = mime,
                        kind = kindHint,
                        projectId = projectId,
                        recordId = recordId,
                        caption = caption
                    )
                }
            }
            _statusBanner.value = result.fold(
                onSuccess = { (att, dedup) ->
                    val orig = AttachmentBlobStore.formatBytes(att.originalBytes)
                    val stored = AttachmentBlobStore.formatBytes(att.storedBytes)
                    val dedupTag = if (dedup) " • Deduplicated (0 B added)" else " • Saved ${att.savingsPercent}%"
                    "Attached ${att.fileName}: $orig → $stored (${att.compressionCodec})$dedupTag"
                },
                onFailure = { "Attach failed: ${it.message}" }
            )
        }
    }

    fun deleteAttachment(id: String) {
        viewModelScope.launch {
            val removed = withContext(Dispatchers.IO) { repo.deleteAttachment(id) }
            if (removed) {
                _statusBanner.value = "Attachment removed and unreferenced storage reclaimed."
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    class Factory(private val container: BrainContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return BrainViewModel(container) as T
        }
    }
}
