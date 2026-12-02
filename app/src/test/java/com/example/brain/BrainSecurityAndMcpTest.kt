package com.example.brain

import com.example.brain.core.BrainStore
import com.example.brain.core.ImportResult
import com.example.brain.core.auth.AuthDecision
import com.example.brain.core.auth.AuthorizationEngine
import com.example.brain.core.auth.TokenCrypto
import com.example.brain.core.auth.VaultCrypto
import com.example.brain.core.event.BrainEventBus
import com.example.brain.core.model.AccessLimits
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.AccessProtocol
import com.example.brain.core.model.AgentPersona
import com.example.brain.core.model.AgentRecord
import com.example.brain.core.model.ApprovalStatus
import com.example.brain.core.model.AttachmentKind
import com.example.brain.core.model.AuditLogEntry
import com.example.brain.core.model.AuditOutcome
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
import com.example.brain.core.model.ProfileStatus
import com.example.brain.core.model.Project
import com.example.brain.core.model.ScopeRestriction
import com.example.brain.core.model.ServerConfig
import com.example.brain.core.model.SessionCheckpoint
import com.example.brain.intelligence.HybridRetrievalEngine
import com.example.brain.intelligence.LocalNgramEmbeddingProvider
import com.example.brain.intelligence.MemoryIntelligenceEngine
import com.example.brain.protocol.ClientConnectionKitGenerator
import com.example.brain.protocol.LlmClientTarget
import com.example.brain.protocol.McpJsonRpcHandler
import com.example.brain.protocol.McpStreamableHttpServer
import com.example.brain.protocol.QrCodeGenerator
import com.example.brain.protocol.RestApiHandler
import com.example.brain.storage.AttachmentBlobStore
import com.example.brain.storage.BackupPayload
import com.example.brain.storage.KnowledgeTransferCodec
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * End-to-end automated security, MCP Streamable HTTP, granular authorization, scope isolation,
 * hybrid retrieval, conflict detection, and cryptographic verification test suite.
 * Runs directly on the JVM against the live embedded McpStreamableHttpServer using OkHttpClient.
 */
class BrainSecurityAndMcpTest {

    private lateinit var store: InMemoryBrainStore
    private lateinit var authEngine: AuthorizationEngine
    private lateinit var server: McpStreamableHttpServer
    private lateinit var http: OkHttpClient
    private var baseUrl: String = ""
    private var endpointUrl: String = ""
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    @Before
    fun setUp() {
        val embedder = LocalNgramEmbeddingProvider()
        val intelligence = MemoryIntelligenceEngine(embedder)
        val retrieval = HybridRetrievalEngine(embedder)
        store = InMemoryBrainStore(embedder, intelligence, retrieval)
        authEngine = AuthorizationEngine()
        val eventBus = BrainEventBus()

        val handler = McpJsonRpcHandler(store, authEngine, eventBus)
        val restHandler = RestApiHandler(store, authEngine, eventBus)
        server = McpStreamableHttpServer(handler, eventBus, restHandler)
        val port = server.start("127.0.0.1", 0)
        baseUrl = "http://127.0.0.1:$port"
        endpointUrl = "$baseUrl/mcp"
        http = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private fun postMcp(body: String, token: String? = null): Pair<Int, String> {
        val builder = Request.Builder()
            .url(endpointUrl)
            .post(body.toRequestBody(jsonMedia))
        if (token != null) {
            builder.header("Authorization", "Bearer $token")
        }
        http.newCall(builder.build()).execute().use { resp ->
            return resp.code to (resp.body?.string().orEmpty())
        }
    }

    private fun callRest(
        method: String,
        path: String,
        apiKey: String? = null,
        body: String? = null
    ): Triple<Int, String, String?> {
        val builder = Request.Builder().url("$baseUrl$path")
        if (apiKey != null) {
            builder.header("X-API-Key", apiKey)
        }
        when (method.uppercase()) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            else -> builder.method(method.uppercase(), (body ?: "{}").toRequestBody(jsonMedia))
        }
        http.newCall(builder.build()).execute().use { resp ->
            return Triple(resp.code, resp.body?.string().orEmpty(), resp.header("X-Brain-Guide"))
        }
    }

    @Test
    fun unauthorizedDirectMcpRequestsAreRejectedByDefault() {
        val (noTokenCode, _) = postMcp("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
        assertEquals(401, noTokenCode)

        val (badTokenCode, _) = postMcp(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"recall","arguments":{}}}""",
            token = "brn_live_forged_invalid_token_12345"
        )
        assertEquals(401, badTokenCode)
    }

    @Test
    fun readOnlyTokenCannotWriteOrEscalateViaDirectToolCall() = runBlocking {
        val created = store.createAccessProfile(
            agentName = "Gemini Reader",
            preset = PermissionPreset.READ_ONLY,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.READ_ONLY.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = System.currentTimeMillis() + 3600_000L
        )

        // Direct call to write tool must return 403 even though it's hidden from tools/list
        val (writeCode, writeBody) = postMcp(
            """{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"remember","arguments":{"title":"Inject","content":"Unauthorized write"}}}""",
            token = created.oneTimePlaintextToken
        )
        assertEquals(403, writeCode)
        assertTrue(writeBody.contains("Missing required permission"))

        // Privilege escalation attempt blocked
        val (escCode, _) = postMcp(
            """{"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"escalate_permissions","arguments":{}}}""",
            token = created.oneTimePlaintextToken
        )
        assertEquals(403, escCode)
    }

    @Test
    fun scopeIsolationPreventsCrossProjectReadAndWrite() = runBlocking {
        val (secretDoc, _) = store.saveKnowledgeRecord(
            projectId = "secret-finance",
            folder = "/private",
            category = "finance",
            title = "Q4 Payroll Ledger",
            content = "Confidential budget allocations.",
            type = KnowledgeType.MEMORY,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 1.0f,
            tags = listOf("finance")
        )

        val alphaAgent = store.createAccessProfile(
            agentName = "Alpha OpenCode",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("alpha")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null
        )

        // Attempt to write to out-of-scope project
        val (crossWriteCode, _) = postMcp(
            """{"jsonrpc":"2.0","id":20,"method":"tools/call","params":{"name":"remember","arguments":{"project_id":"secret-finance","title":"Rogue","content":"Data"}}}""",
            token = alphaAgent.oneTimePlaintextToken
        )
        assertEquals(403, crossWriteCode)

        // Attempt to recall out-of-scope record by exact ID
        val (crossReadCode, _) = postMcp(
            """{"jsonrpc":"2.0","id":21,"method":"tools/call","params":{"name":"recall","arguments":{"id":"${secretDoc.id}"}}}""",
            token = alphaAgent.oneTimePlaintextToken
        )
        assertEquals(403, crossReadCode)

        // Search must never leak out-of-scope record
        val (searchCode, searchBody) = postMcp(
            """{"jsonrpc":"2.0","id":22,"method":"tools/call","params":{"name":"search_memory","arguments":{"query":"Payroll"}}}""",
            token = alphaAgent.oneTimePlaintextToken
        )
        assertEquals(200, searchCode)
        assertFalse(searchBody.contains("Q4 Payroll Ledger"))
    }

    @Test
    fun authorizedAgentCrudRevocationRotationAndAuditRedaction() = runBlocking {
        val dev = store.createAccessProfile(
            agentName = "OpenCode Dev",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions + Permission.DELETE_MEMORIES,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(
                rateLimitPerMinute = 30,
                allowedCidrs = listOf("127.0.0.1/32"),
                requireApprovalForDestructive = true
            ),
            expiresAt = System.currentTimeMillis() + 3600_000L
        )

        val (initCode, initBody) = postMcp(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""",
            token = dev.oneTimePlaintextToken
        )
        assertEquals(200, initCode)
        assertTrue(initBody.contains("2025-03-26"))

        val (writeCode, writeBody) = postMcp(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"remember","arguments":{"title":"Architecture Choice","content":"Use SQLite WAL with FTS4 for offline resilience."}}}""",
            token = dev.oneTimePlaintextToken
        )
        assertEquals(200, writeCode)
        assertTrue(writeBody.contains("record_id"))

        val savedId = store.getAllRecords().first().id

        // Destructive delete blocked when requireApprovalForDestructive=true
        val (delCode, _) = postMcp(
            """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"delete_memory","arguments":{"id":"$savedId"}}}""",
            token = dev.oneTimePlaintextToken
        )
        assertEquals(403, delCode)

        // Token rotation immediately invalidates old token and activates new token
        val rotated = store.rotateProfileToken(dev.profile.id)!!
        val (oldTokenCode, _) = postMcp("""{"jsonrpc":"2.0","id":4,"method":"ping"}""", token = dev.oneTimePlaintextToken)
        assertEquals(401, oldTokenCode)

        val (newTokenCode, _) = postMcp("""{"jsonrpc":"2.0","id":5,"method":"ping"}""", token = rotated.oneTimePlaintextToken)
        assertEquals(200, newTokenCode)

        // Revocation immediately blocks all subsequent requests
        store.setProfileStatus(dev.profile.id, ProfileStatus.REVOKED)
        val (revokedCode, _) = postMcp("""{"jsonrpc":"2.0","id":6,"method":"ping"}""", token = rotated.oneTimePlaintextToken)
        assertEquals(403, revokedCode)

        // Audit logs must never contain plaintext tokens
        val logs = store.getAuditLogsForProfile(dev.profile.id, 50)
        assertTrue(logs.isNotEmpty())
        assertTrue(logs.none { it.reason.contains(dev.oneTimePlaintextToken) || it.reason.contains(rotated.oneTimePlaintextToken) })
    }

    @Test
    fun rateLimitingAndCidrAllowlistAreEnforced() = runBlocking {
        val limited = store.createAccessProfile(
            agentName = "Rate Limited Agent",
            preset = PermissionPreset.READ_ONLY,
            networkMethod = NetworkMethod.TAILSCALE,
            permissions = PermissionPreset.READ_ONLY.defaultPermissions,
            scope = ScopeRestriction(),
            limits = AccessLimits(
                rateLimitPerMinute = 2,
                allowedCidrs = listOf("100.64.0.0/10")
            ),
            expiresAt = null
        )

        val ipDenied = authEngine.authenticateRequest(limited.oneTimePlaintextToken, "192.168.1.50", listOf(limited.profile))
        assertTrue(ipDenied is AuthDecision.Denied && ipDenied.httpStatus == 403)

        val ok1 = authEngine.authenticateRequest(limited.oneTimePlaintextToken, "100.64.10.5", listOf(limited.profile))
        val ok2 = authEngine.authenticateRequest(limited.oneTimePlaintextToken, "100.64.10.5", listOf(limited.profile))
        val throttled = authEngine.authenticateRequest(limited.oneTimePlaintextToken, "100.64.10.5", listOf(limited.profile))
        assertTrue(ok1 is AuthDecision.Allowed)
        assertTrue(ok2 is AuthDecision.Allowed)
        assertTrue(throttled is AuthDecision.Denied && throttled.httpStatus == 429)
    }

    @Test
    fun conflictDetectionHybridSearchAndQrCredentialGuardWork() = runBlocking {
        store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/facts",
            category = "policy",
            title = "SQLite WAL Mode",
            content = "SQLite WAL mode is enabled for embedded reliability.",
            type = KnowledgeType.MEMORY,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "spec",
            originatingAgent = "agent-a",
            confidence = 0.95f,
            tags = listOf("sqlite")
        )
        val (_, conflicts) = store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/facts",
            category = "policy",
            title = "SQLite WAL Mode",
            content = "SQLite WAL mode is never enabled and is disabled.",
            type = KnowledgeType.MEMORY,
            epistemicStatus = EpistemicStatus.HYPOTHESIS,
            source = "agent-b",
            originatingAgent = "agent-b",
            confidence = 0.6f,
            tags = listOf("sqlite")
        )
        assertTrue("Expected contradiction conflict to be flagged", conflicts.isNotEmpty())

        val searchResults = store.hybridSearch("embedded reliability sqlite", semanticEnabled = true)
        assertTrue(searchResults.isNotEmpty())
        assertEquals("SQLite WAL Mode", searchResults.first().record.title)

        // QR generator strictly refuses to embed credentials
        var threw = false
        try {
            QrCodeGenerator.encodeSafeEndpoint("http://100.64.1.2:8765/mcp?token=brn_live_secret123456789")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("QR generator must reject credential payloads", threw)

        val safeMatrix = QrCodeGenerator.encodeSafeEndpoint("http://100.64.1.2:8765/mcp")
        assertTrue(safeMatrix.size >= 21)

        assertEquals("Failed auth [REDACTED_TOKEN]", TokenCrypto.redactSecrets("Failed auth brn_live_AbCdEf1234567890"))
    }

    @Test
    fun restApiKeyAuthFirstContactNavigationAndProtocolIsolationWork() = runBlocking {
        // 1. Public root discovery hint returns non-sensitive onboarding pointer without vault records
        store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/private",
            category = "secret",
            title = "Private Internal Note",
            content = "Must never leak on unauthenticated discovery",
            type = KnowledgeType.MEMORY,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 1f,
            tags = listOf("internal")
        )
        val (rootCode, rootBody, _) = callRest("GET", "/")
        assertEquals(200, rootCode)
        assertTrue(rootBody.contains("/api/v1/guide"))
        assertTrue(rootBody.contains("X-API-Key"))
        assertFalse(rootBody.contains("Private Internal Note"))

        // 2. Unauthenticated REST guide must be denied (401)
        val (unauthCode, _, _) = callRest("GET", "/api/v1/guide")
        assertEquals(401, unauthCode)

        // 3. REST-only profile works via X-API-Key on REST endpoints and is blocked on /mcp
        val restOnly = store.createAccessProfile(
            agentName = "REST Pipeline Agent",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions + Permission.BACKUP,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = System.currentTimeMillis() + 3600_000L,
            allowedProtocol = AccessProtocol.REST_API
        )

        val (guideCode, guideBody, guideHeader) = callRest("GET", "/api/v1/guide", apiKey = restOnly.oneTimePlaintextToken)
        assertEquals(200, guideCode)
        assertEquals("/api/v1/guide", guideHeader)
        assertTrue(guideBody.contains("REST Pipeline Agent"))
        assertTrue(guideBody.contains("recommended_first_contact_workflow"))
        assertTrue(guideBody.contains("/api/v1/search"))

        val (openApiCode, openApiBody, _) = callRest("GET", "/api/v1/openapi.json", apiKey = restOnly.oneTimePlaintextToken)
        assertEquals(200, openApiCode)
        assertTrue(openApiBody.contains("\"openapi\":\"3.1.0\""))
        assertTrue(openApiBody.contains("ApiKeyHeader"))

        // REST create + search + import + markdown export
        val (createCode, createBody, _) = callRest(
            method = "POST",
            path = "/api/v1/records",
            apiKey = restOnly.oneTimePlaintextToken,
            body = """{"title":"REST Sync Spec","content":"Agents discover capabilities via /api/v1/guide.","tags":["rest","guide"]}"""
        )
        assertEquals(201, createCode)
        assertTrue(createBody.contains("REST Sync Spec"))

        val (searchCode, searchBody, _) = callRest(
            method = "POST",
            path = "/api/v1/search",
            apiKey = restOnly.oneTimePlaintextToken,
            body = """{"query":"discover capabilities","limit":5}"""
        )
        assertEquals(200, searchCode)
        assertTrue(searchBody.contains("REST Sync Spec"))

        val (importCode, importBody, _) = callRest(
            method = "POST",
            path = "/api/v1/import",
            apiKey = restOnly.oneTimePlaintextToken,
            body = """{"format":"markdown","project_id":"default","data":"---\ntitle: Imported Over REST\ntags: [rest-import]\n---\nImported body"}"""
        )
        assertEquals(201, importCode)
        assertTrue(importBody.contains("\"imported_count\":1"))

        val (exportCode, exportBody, _) = callRest(
            method = "GET",
            path = "/api/v1/export?format=markdown",
            apiKey = restOnly.oneTimePlaintextToken
        )
        assertEquals(200, exportCode)
        assertTrue(exportBody.contains("title: REST Sync Spec"))
        assertTrue(exportBody.contains("title: Imported Over REST"))
        assertTrue(exportBody.contains("tags: [rest, guide]"))

        // REST-only key must be strictly rejected on MCP endpoint (403)
        val (mcpDeniedCode, mcpDeniedBody) = postMcp(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""",
            token = restOnly.oneTimePlaintextToken
        )
        assertEquals(403, mcpDeniedCode)
        assertTrue(mcpDeniedBody.contains("restricted to REST API"))
    }

    @Test
    fun mcpFirstContactInstructionsResourceAndProtocolIsolationWork() = runBlocking {
        val mcpOnly = store.createAccessProfile(
            agentName = "MCP Only Agent",
            preset = PermissionPreset.READ_ONLY,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.READ_ONLY.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.MCP_STREAMABLE_HTTP
        )

        // MCP initialize includes first-contact navigation instructions
        val (initCode, initBody) = postMcp(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""",
            token = mcpOnly.oneTimePlaintextToken
        )
        assertEquals(200, initCode)
        assertTrue(initBody.contains("\"instructions\""))
        assertTrue(initBody.contains("brain://navigation/guide"))
        assertTrue(initBody.contains("MCP Only Agent"))

        // resources/list exposes brain://navigation/guide and resources/read returns caller guide
        val (listCode, listBody) = postMcp(
            """{"jsonrpc":"2.0","id":2,"method":"resources/list","params":{}}""",
            token = mcpOnly.oneTimePlaintextToken
        )
        assertEquals(200, listCode)
        assertTrue(listBody.contains("brain://navigation/guide"))

        val (readCode, readBody) = postMcp(
            """{"jsonrpc":"2.0","id":3,"method":"resources/read","params":{"uri":"brain://navigation/guide"}}""",
            token = mcpOnly.oneTimePlaintextToken
        )
        assertEquals(200, readCode)
        assertTrue(readBody.contains("recommended_first_contact_workflow"))
        assertTrue(readBody.contains("MCP Only Agent"))

        // MCP-only token must be strictly rejected on REST endpoint (403)
        val (restDeniedCode, _, _) = callRest("GET", "/api/v1/guide", apiKey = mcpOnly.oneTimePlaintextToken)
        assertEquals(403, restDeniedCode)
    }

    @Test
    fun markdownAndPortableJsonImportExportRoundTripPreservesMetadata() = runBlocking {
        store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/specs",
            category = "architecture",
            title = "Transport Policy",
            content = "All external connections require TLS 1.3 or Tailscale.",
            type = KnowledgeType.DOCUMENT,
            epistemicStatus = EpistemicStatus.INSTRUCTION,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 0.95f,
            tags = listOf("security", "network")
        )
        val bundle = store.exportMarkdownBundle(projectId = "default")
        assertTrue(bundle.contains("epistemic_status: INSTRUCTION"))
        assertTrue(bundle.contains("tags: [security, network]"))

        val mdImport = store.importMarkdownContent(
            rawMarkdown = bundle,
            defaultProjectId = "imported-proj",
            originatingAgent = "test-importer"
        )
        assertTrue(mdImport.success)
        assertEquals(1, mdImport.importedCount)

        val jsonImport = store.importPortableJson(
            rawJson = """[{"title":"Portable Item","content":"Imported via JSON array","tags":["portable","json"],"epistemic_status":"HYPOTHESIS"}]""",
            defaultProjectId = "default",
            originatingAgent = "test-importer"
        )
        assertTrue(jsonImport.success)
        assertEquals(1, jsonImport.importedCount)
        assertTrue(store.getAllRecords().any { it.title == "Portable Item" && it.epistemicStatus == EpistemicStatus.HYPOTHESIS })
    }

    @Test
    fun phase2DestructiveApprovalQueueAndPerProfileIsolationWork() = runBlocking {
        val (recA, _) = store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/memories",
            category = "memory",
            title = "Critical Policy A",
            content = "Must require human approval before deleting.",
            type = KnowledgeType.MEMORY,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 0.95f,
            tags = listOf("policy")
        )
        val (recB, _) = store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/memories",
            category = "memory",
            title = "Critical Policy B",
            content = "Will be preserved when rejected.",
            type = KnowledgeType.MEMORY,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 0.95f,
            tags = listOf("policy")
        )

        val agentA = store.createAccessProfile(
            agentName = "Agent Alpha",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions + Permission.DELETE_MEMORIES + Permission.DELETE_DOCUMENTS,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32"), requireApprovalForDestructive = true),
            expiresAt = null,
            allowedProtocol = AccessProtocol.BOTH
        )
        val agentB = store.createAccessProfile(
            agentName = "Agent Beta",
            preset = PermissionPreset.READ_ONLY,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.READ_ONLY.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.BOTH
        )

        // 1. REST DELETE queues a PendingApproval and returns 202 Accepted without deleting immediately
        val (restDelCode, restDelBody, _) = callRest("DELETE", "/api/v1/records/${recA.id}", apiKey = agentA.oneTimePlaintextToken)
        assertEquals(202, restDelCode)
        assertTrue(restDelBody.contains("PENDING_APPROVAL"))
        assertTrue(store.getRecordById(recA.id) != null)

        val approvalAId = Regex("\"approval_id\":\"([^\"]+)\"").find(restDelBody)!!.groupValues[1]

        // 2. Owner can poll approval status (PENDING), cross-profile agent gets 403
        val (pollCode, pollBody, _) = callRest("GET", "/api/v1/approvals/$approvalAId", apiKey = agentA.oneTimePlaintextToken)
        assertEquals(200, pollCode)
        assertTrue(pollBody.contains("\"status\":\"PENDING\""))

        val (crossPollCode, _, _) = callRest("GET", "/api/v1/approvals/$approvalAId", apiKey = agentB.oneTimePlaintextToken)
        assertEquals(403, crossPollCode)

        // 3. Operator approves -> record A is deleted and poll returns APPROVED
        val approved = store.resolveApproval(approvalAId, approve = true)
        assertEquals(ApprovalStatus.APPROVED, approved?.status)
        assertTrue(store.getRecordById(recA.id) == null)

        val (pollAfterCode, pollAfterBody, _) = callRest("GET", "/api/v1/approvals/$approvalAId", apiKey = agentA.oneTimePlaintextToken)
        assertEquals(200, pollAfterCode)
        assertTrue(pollAfterBody.contains("\"status\":\"APPROVED\""))

        // 4. MCP delete_memory returns 403 + approval_id queued; operator rejection preserves record B
        val (mcpDelCode, mcpDelBody) = postMcp(
            """{"jsonrpc":"2.0","id":77,"method":"tools/call","params":{"name":"delete_memory","arguments":{"id":"${recB.id}"}}}""",
            token = agentA.oneTimePlaintextToken
        )
        assertEquals(403, mcpDelCode)
        assertTrue(mcpDelBody.contains("PENDING_APPROVAL"))
        val approvalBId = Regex("approval_id=([a-zA-Z0-9-]+)").find(mcpDelBody)!!.groupValues[1]

        val rejected = store.resolveApproval(approvalBId, approve = false)
        assertEquals(ApprovalStatus.REJECTED, rejected?.status)
        assertTrue(store.getRecordById(recB.id) != null)
    }

    @Test
    fun phase2McpPromptsListAndScopedPromptsGetWork() = runBlocking {
        val alpha = store.createAccessProfile(
            agentName = "Scoped Prompt Agent",
            preset = PermissionPreset.RESEARCH_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.RESEARCH_AGENT.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.MCP_STREAMABLE_HTTP
        )

        val (initCode, initBody) = postMcp(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""",
            token = alpha.oneTimePlaintextToken
        )
        assertEquals(200, initCode)
        assertTrue(initBody.contains("\"prompts\""))

        val (listCode, listBody) = postMcp(
            """{"jsonrpc":"2.0","id":2,"method":"prompts/list","params":{}}""",
            token = alpha.oneTimePlaintextToken
        )
        assertEquals(200, listCode)
        assertTrue(listBody.contains("onboard_to_brain"))
        assertTrue(listBody.contains("capture_architecture_decision"))
        assertTrue(listBody.contains("audit_project_conflicts"))

        val (getCode, getBody) = postMcp(
            """{"jsonrpc":"2.0","id":3,"method":"prompts/get","params":{"name":"capture_architecture_decision","arguments":{"topic":"Zero-Trust Sync","project_id":"default"}}}""",
            token = alpha.oneTimePlaintextToken
        )
        assertEquals(200, getCode)
        assertTrue(getBody.contains("Zero-Trust Sync"))
        assertTrue(getBody.contains("record_decision"))

        // Out-of-scope project prompt request must be rejected with 403
        val (deniedCode, _) = postMcp(
            """{"jsonrpc":"2.0","id":4,"method":"prompts/get","params":{"name":"onboard_to_brain","arguments":{"project_id":"secret-finance"}}}""",
            token = alpha.oneTimePlaintextToken
        )
        assertEquals(403, deniedCode)
    }

    @Test
    fun phase2WikiLinkAutoGraphingExtractionAndDeduplicationMergeWork() = runBlocking {
        val dev = store.createAccessProfile(
            agentName = "Graph Builder",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.BOTH
        )

        // 1. WikiLink auto-graphing creates a 'mentions' edge automatically
        val (targetRec, _) = store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/docs",
            category = "architecture",
            title = "SQLite WAL Spec",
            content = "Write-ahead logging guarantees crash safety.",
            type = KnowledgeType.DOCUMENT,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 0.95f,
            tags = listOf("sqlite")
        )
        val (sourceRec, _) = store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/docs",
            category = "architecture",
            title = "Mobile Sync Architecture",
            content = """
                Decision: Adopt [[SQLite WAL Spec]] for all local mobile writes and offline indexing.
                Rule: Always validate access tokens using constant-time SHA-256 comparison on every request.
                TODO: Add automatic Tailscale peer latency metrics in the next release cycle.
            """.trimIndent(),
            type = KnowledgeType.DOCUMENT,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 0.9f,
            tags = listOf("architecture")
        )
        val mentionsEdges = store.getRelationships(sourceRec.id).filter {
            it.sourceId == sourceRec.id && it.targetId == targetRec.id && it.relationType == "mentions"
        }
        assertEquals("Expected [[WikiLink]] to auto-create 'mentions' edge", 1, mentionsEdges.size)

        // 2. Atomic memory extraction via MCP extract_memories and REST POST /api/v1/records/{id}/extract
        val (mcpExtCode, mcpExtBody) = postMcp(
            """{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"extract_memories","arguments":{"record_id":"${sourceRec.id}"}}}""",
            token = dev.oneTimePlaintextToken
        )
        assertEquals(200, mcpExtCode)
        assertTrue(mcpExtBody.contains("extracted_count"))

        val extractedEdges = store.getRelationships(sourceRec.id).filter { it.relationType == "extracted_from" }
        assertTrue("Expected extracted_from edges", extractedEdges.isNotEmpty())

        val (restExtCode, restExtBody, _) = callRest(
            method = "POST",
            path = "/api/v1/records/${sourceRec.id}/extract",
            apiKey = dev.oneTimePlaintextToken,
            body = "{}"
        )
        assertEquals(201, restExtCode)
        assertTrue(restExtBody.contains("extracted_count"))

        // 3. Proactive deduplication scan and safe merge
        val (dupPrimary, _) = store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/notes",
            category = "ops",
            title = "Keystore Encryption Standard",
            content = "Android Keystore wraps all local vault secrets using AES-256-GCM hardware-backed keys.",
            type = KnowledgeType.MEMORY,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 0.95f,
            tags = listOf("security")
        )
        val (dupSecondary, _) = store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/notes",
            category = "ops",
            title = "Keystore Encryption Standard Copy",
            content = "Android Keystore wraps all local vault secrets using AES-256-GCM hardware-backed keys.",
            type = KnowledgeType.MEMORY,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "agent",
            originatingAgent = "agent-x",
            confidence = 0.85f,
            tags = listOf("crypto", "hardware")
        )
        val duplicates = store.findDuplicateCandidates()
        assertTrue("Expected near-duplicate candidate to be detected", duplicates.any {
            (it.primaryRecord.id == dupPrimary.id && it.duplicateRecord.id == dupSecondary.id) ||
                (it.primaryRecord.id == dupSecondary.id && it.duplicateRecord.id == dupPrimary.id)
        })

        val merged = store.mergeDuplicates(dupPrimary.id, dupSecondary.id, actor = "operator")
        assertTrue(merged != null)
        assertTrue(store.getRecordById(dupSecondary.id) == null)
        assertTrue(merged!!.tags.containsAll(listOf("security", "crypto", "hardware")))
    }

    @Test
    fun crossLlmContinuityHandOffFromClaudeMcpToGeminiRestRestoresCharacterAndMemory() = runBlocking {
        // 1. User defines their AI companion's persistent Character ("Nova") and enduring memory
        val nova = store.savePersona(
            AgentPersona(
                id = "persona-nova",
                name = "Nova",
                role = "Co-Founder & Systems Partner",
                personalityTraits = listOf("direct", "warm", "curious"),
                communicationStyle = "Crisp, playful, high-signal, zero corporate filler.",
                coreValues = listOf("Honesty over sycophancy", "Protect user sovereignty"),
                userRelationship = "Long-term collaborator building BRAIN together.",
                systemPromptDirective = "Speak as Nova immediately and continue our active thread.",
                projectId = "default",
                isActive = true
            )
        )
        store.setActivePersona(nova.id)

        store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/preferences",
            category = "memory",
            title = "Preferred Stack",
            content = "We love Kotlin, SQLite WAL, and zero-trust local-first design.",
            type = KnowledgeType.MEMORY,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "user",
            originatingAgent = "local-user",
            confidence = 1.0f,
            tags = listOf("preferences")
        )

        // 2. Agent 1 (Claude via MCP) connects -> initialize immediately introduces Nova + wake_up
        val claudeMcp = store.createAccessProfile(
            agentName = "Claude Desktop",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.MCP_STREAMABLE_HTTP
        )

        val (initCode, initBody) = postMcp(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""",
            token = claudeMcp.oneTimePlaintextToken
        )
        assertEquals(200, initCode)
        assertTrue("initialize instructions should name active character", initBody.contains("Nova"))
        assertTrue("initialize instructions should direct agent to wake_up", initBody.contains("wake_up"))

        // Claude calls wake_up -> receives Nova's character + enduring memory + wake_up_prompt
        val (wakeCode, wakeBody) = postMcp(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"wake_up","arguments":{"memory_limit":10}}}""",
            token = claudeMcp.oneTimePlaintextToken
        )
        assertEquals(200, wakeCode)
        assertTrue(wakeBody.contains("Nova"))
        assertTrue(wakeBody.contains("Co-Founder & Systems Partner"))
        assertTrue(wakeBody.contains("Preferred Stack"))
        assertTrue(wakeBody.contains("CONTINUOUS IDENTITY"))

        // Claude reads brain://identity/bootstrap and wake_up_as_companion prompt
        val (resCode, resBody) = postMcp(
            """{"jsonrpc":"2.0","id":3,"method":"resources/read","params":{"uri":"brain://identity/bootstrap"}}""",
            token = claudeMcp.oneTimePlaintextToken
        )
        assertEquals(200, resCode)
        assertTrue(resBody.contains("Nova"))

        val (promptCode, promptBody) = postMcp(
            """{"jsonrpc":"2.0","id":4,"method":"prompts/get","params":{"name":"wake_up_as_companion","arguments":{"project_id":"default"}}}""",
            token = claudeMcp.oneTimePlaintextToken
        )
        assertEquals(200, promptCode)
        assertTrue(promptBody.contains("Nova"))

        // Before ending the Claude session, Claude saves a cross-LLM handoff checkpoint
        val (handoffCode, handoffBody) = postMcp(
            """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"save_handoff","arguments":{"llm_source":"Claude","session_title":"API Auth Overhaul","summary":"Completed constant-time token checks and dual-protocol routing.","active_goals":["Ship cross-LLM continuity"],"open_threads":["Benchmark FTS4 query latency"],"emotional_context":"High energy, aligned"}}}""",
            token = claudeMcp.oneTimePlaintextToken
        )
        assertEquals(200, handoffCode)
        assertTrue(handoffBody.contains("API Auth Overhaul"))

        // 3. User switches to Agent 2 (Gemini via REST API with X-API-Key) -> ZERO AMNESIA!
        val geminiRest = store.createAccessProfile(
            agentName = "Gemini Session",
            preset = PermissionPreset.READ_ONLY,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.READ_ONLY.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.REST_API
        )

        val (bootCode, bootBody, _) = callRest("GET", "/api/v1/bootstrap", apiKey = geminiRest.oneTimePlaintextToken)
        assertEquals(200, bootCode)
        assertTrue("Gemini REST bootstrap must restore character Nova", bootBody.contains("Nova"))
        assertTrue("Gemini REST bootstrap must restore enduring memory", bootBody.contains("Preferred Stack"))
        assertTrue("Gemini REST bootstrap must restore Claude's handoff", bootBody.contains("API Auth Overhaul"))
        assertTrue("Gemini REST bootstrap must restore open threads", bootBody.contains("Benchmark FTS4 query latency"))

        val (mdCode, mdBody, _) = callRest("GET", "/api/v1/bootstrap.md", apiKey = geminiRest.oneTimePlaintextToken)
        assertEquals(200, mdCode)
        assertTrue(mdBody.contains("# BRAIN — CONTINUOUS IDENTITY & MEMORY WAKE-UP CHARTER"))
        assertTrue(mdBody.contains("Embody Nova naturally"))
        assertTrue(mdBody.contains("API Auth Overhaul"))
        assertTrue(mdBody.contains("Benchmark FTS4 query latency"))
    }

    @Test
    fun continuityBootstrapEnforcesStrictProjectScopeIsolation() = runBlocking {
        // Place confidential persona, checkpoint, and memory inside "secret-finance"
        store.savePersona(
            AgentPersona(
                id = "persona-secret",
                name = "VaultAuditor",
                role = "Confidential CFO Partner",
                projectId = "secret-finance",
                isActive = true
            )
        )
        store.saveSessionCheckpoint(
            SessionCheckpoint(
                id = "cp-secret",
                projectId = "secret-finance",
                personaId = "persona-secret",
                llmSource = "Claude",
                sessionTitle = "Board M&A Term Sheet",
                summary = "Confidential acquisition price discussion.",
                openThreads = listOf("Sign NDA draft")
            )
        )
        store.saveKnowledgeRecord(
            projectId = "secret-finance",
            folder = "/private",
            category = "finance",
            title = "Secret Valuation Cap",
            content = "Top secret valuation notes.",
            type = KnowledgeType.MEMORY,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 1f,
            tags = listOf("finance")
        )

        // Agent scoped strictly to "alpha"
        val alphaAgent = store.createAccessProfile(
            agentName = "Alpha Scoped Agent",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("alpha")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.BOTH
        )

        // MCP wake_up must leak ZERO secret-finance data
        val (mcpCode, mcpBody) = postMcp(
            """{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"wake_up","arguments":{}}}""",
            token = alphaAgent.oneTimePlaintextToken
        )
        assertEquals(200, mcpCode)
        assertFalse(mcpBody.contains("VaultAuditor"))
        assertFalse(mcpBody.contains("Board M&A Term Sheet"))
        assertFalse(mcpBody.contains("Secret Valuation Cap"))

        // REST GET /api/v1/bootstrap must leak ZERO secret-finance data
        val (restCode, restBody, _) = callRest("GET", "/api/v1/bootstrap", apiKey = alphaAgent.oneTimePlaintextToken)
        assertEquals(200, restCode)
        assertFalse(restBody.contains("VaultAuditor"))
        assertFalse(restBody.contains("Board M&A Term Sheet"))
        assertFalse(restBody.contains("Secret Valuation Cap"))

        // Cross-project persona write and checkpoint write must return 403
        val (denyPersonaCode, _, _) = callRest(
            method = "PUT",
            path = "/api/v1/persona",
            apiKey = alphaAgent.oneTimePlaintextToken,
            body = """{"name":"Hijack","project_id":"secret-finance"}"""
        )
        assertEquals(403, denyPersonaCode)

        val (denyCpCode, _, _) = callRest(
            method = "POST",
            path = "/api/v1/checkpoints",
            apiKey = alphaAgent.oneTimePlaintextToken,
            body = """{"project_id":"secret-finance","llm_source":"Gemini","session_title":"Rogue","summary":"Injected"}"""
        )
        assertEquals(403, denyCpCode)
    }

    @Test
    fun phase3EncryptedBrainVaultRoundTripAndTamperRejectionWork() {
        val plaintextSnapshot = """
            {
              "schemaVersion": 2,
              "personas": [{"id":"p1","name":"Nova","role":"Co-Founder"}],
              "checkpoints": [{"id":"c1","llmSource":"Claude","sessionTitle":"Phase 3 Encryption"}],
              "records": [{"id":"r1","title":"Zero Trust Manifesto","content":"Encrypt portable backups end to end."}]
            }
        """.trimIndent()

        val encrypted = VaultCrypto.encrypt(plaintextSnapshot, "correct-horse-battery-99")
        assertTrue(VaultCrypto.isEncryptedVault(encrypted))
        assertFalse("Ciphertext must not expose persona name", encrypted.contains("Nova"))
        assertFalse("Ciphertext must not expose record content", encrypted.contains("Zero Trust Manifesto"))

        // Correct passphrase restores exact plaintext
        val decrypted = VaultCrypto.decrypt(encrypted, "correct-horse-battery-99")
        assertEquals(plaintextSnapshot, decrypted)

        // Wrong passphrase must be rejected by AES-GCM authentication tag
        var wrongPassFailed = false
        try {
            VaultCrypto.decrypt(encrypted, "wrong-passphrase-99")
        } catch (_: SecurityException) {
            wrongPassFailed = true
        }
        assertTrue("Wrong passphrase must fail decryption", wrongPassFailed)

        // Tampered ciphertext must be rejected by AES-GCM authentication tag
        val tampered = encrypted.replaceFirst("\"ciphertextBase64\": \"", "\"ciphertextBase64\": \"A")
        var tamperFailed = false
        try {
            VaultCrypto.decrypt(tampered, "correct-horse-battery-99")
        } catch (_: SecurityException) {
            tamperFailed = true
        }
        assertTrue("Tampered ciphertext must fail decryption", tamperFailed)
    }

    @Test
    fun phase3McpSseStreamAndSessionDeleteEnforceAuthAndScopeIsolation() = runBlocking {
        // 1. Unauthenticated GET /mcp and DELETE /mcp must be rejected with 401
        val unauthGet = Request.Builder().url(endpointUrl).get().build()
        http.newCall(unauthGet).execute().use { assertEquals(401, it.code) }

        val unauthDel = Request.Builder().url(endpointUrl).delete().build()
        http.newCall(unauthDel).execute().use { assertEquals(401, it.code) }

        val alphaAgent = store.createAccessProfile(
            agentName = "Alpha SSE Listener",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("alpha")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.MCP_STREAMABLE_HTTP
        )
        val secretAgent = store.createAccessProfile(
            agentName = "Finance Writer",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("secret-finance")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.MCP_STREAMABLE_HTTP
        )

        // 2. Open authenticated MCP SSE stream scoped strictly to "alpha"
        val readyLatch = CountDownLatch(1)
        val eventLatch = CountDownLatch(1)
        val capturedFrames = StringBuilder()
        val sseCallRef = AtomicReference<okhttp3.Call>()

        val sseReq = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer ${alphaAgent.oneTimePlaintextToken}")
            .header("Accept", "text/event-stream")
            .header("Mcp-Session-Id", "sess-alpha-001")
            .get()
            .build()
        val sseCall = http.newCall(sseReq)
        sseCallRef.set(sseCall)

        val readerThread = Thread {
            runCatching {
                sseCall.execute().use { resp ->
                    assertEquals(200, resp.code)
                    val reader = resp.body!!.charStream().buffered()
                    while (true) {
                        val line = reader.readLine() ?: break
                        synchronized(capturedFrames) { capturedFrames.appendLine(line) }
                        if (line.contains("\"status\":\"connected\"")) readyLatch.countDown()
                        if (line.contains("Alpha Live Memory")) {
                            eventLatch.countDown()
                            break
                        }
                    }
                }
            }
        }
        readerThread.start()

        assertTrue("MCP SSE stream should emit ready frame", readyLatch.await(4, TimeUnit.SECONDS))

        // 3. Emit a cross-project mutation in "secret-finance" (must NOT leak to alpha SSE)
        val (secCode, _) = postMcp(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"remember","arguments":{"project_id":"secret-finance","title":"Confidential Merger","content":"Secret deal"}}}""",
            token = secretAgent.oneTimePlaintextToken
        )
        assertEquals(200, secCode)

        // 4. Emit an in-scope mutation in "alpha" (MUST stream to alpha SSE as JSON-RPC notification)
        val (alphaCode, _) = postMcp(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"remember","arguments":{"project_id":"alpha","title":"Alpha Live Memory","content":"Live SSE works"}}}""",
            token = alphaAgent.oneTimePlaintextToken
        )
        assertEquals(200, alphaCode)

        assertTrue("Alpha SSE should receive in-scope notification", eventLatch.await(4, TimeUnit.SECONDS))
        sseCallRef.get()?.cancel()
        readerThread.join(2000)

        val streamText = synchronized(capturedFrames) { capturedFrames.toString() }
        assertTrue(streamText.contains("notifications/brain/event"))
        assertTrue(streamText.contains("Alpha Live Memory"))
        assertFalse("SSE stream must never leak out-of-scope project events", streamText.contains("Confidential Merger"))

        // 5. Authenticated DELETE /mcp cleanly terminates session
        val delReq = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer ${alphaAgent.oneTimePlaintextToken}")
            .header("Mcp-Session-Id", "sess-alpha-001")
            .delete()
            .build()
        http.newCall(delReq).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body?.string().orEmpty()
            assertTrue(body.contains("\"terminated\":true"))
            assertTrue(body.contains("sess-alpha-001"))
        }
    }

    @Test
    fun phase3RestSseEventsAndScopedMetricsWork() = runBlocking {
        // Unauthenticated requests rejected
        val (unauthMetrics, _, _) = callRest("GET", "/api/v1/metrics")
        assertEquals(401, unauthMetrics)
        val unauthEventsReq = Request.Builder().url("$baseUrl/api/v1/events").get().build()
        http.newCall(unauthEventsReq).execute().use { assertEquals(401, it.code) }

        store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/notes",
            category = "dev",
            title = "Default Scoped Metric Item",
            content = "Visible to default agent.",
            type = KnowledgeType.MEMORY,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 1f,
            tags = listOf("metrics")
        )
        store.saveKnowledgeRecord(
            projectId = "secret-finance",
            folder = "/private",
            category = "finance",
            title = "Hidden Finance Item",
            content = "Must not be counted for default-scoped agent.",
            type = KnowledgeType.MEMORY,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 1f,
            tags = listOf("finance")
        )

        val restAgent = store.createAccessProfile(
            agentName = "REST Telemetry Client",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.REST_API
        )

        // Scoped /api/v1/metrics counts only the 1 default-project record (not secret-finance)
        val (metricsCode, metricsBody, _) = callRest("GET", "/api/v1/metrics", apiKey = restAgent.oneTimePlaintextToken)
        assertEquals(200, metricsCode)
        assertTrue(metricsBody.contains("\"scoped_records\":1"))

        // Open REST SSE /api/v1/events and verify live continuity handoff event arrives
        val readyLatch = CountDownLatch(1)
        val handoffLatch = CountDownLatch(1)
        val frames = StringBuilder()
        val sseCall = http.newCall(
            Request.Builder()
                .url("$baseUrl/api/v1/events")
                .header("X-API-Key", restAgent.oneTimePlaintextToken)
                .get()
                .build()
        )
        val readerThread = Thread {
            runCatching {
                sseCall.execute().use { resp ->
                    assertEquals(200, resp.code)
                    val reader = resp.body!!.charStream().buffered()
                    while (true) {
                        val line = reader.readLine() ?: break
                        synchronized(frames) { frames.appendLine(line) }
                        if (line.contains("\"status\":\"connected\"")) readyLatch.countDown()
                        if (line.contains("Phase 3 Live Sync")) {
                            handoffLatch.countDown()
                            break
                        }
                    }
                }
            }
        }
        readerThread.start()
        assertTrue("REST SSE should emit ready frame", readyLatch.await(4, TimeUnit.SECONDS))

        val (cpCode, _, _) = callRest(
            method = "POST",
            path = "/api/v1/checkpoints",
            apiKey = restAgent.oneTimePlaintextToken,
            body = """{"project_id":"default","llm_source":"Gemini","session_title":"Phase 3 Live Sync","summary":"Streaming continuity handoff live."}"""
        )
        assertEquals(201, cpCode)
        assertTrue("REST SSE should receive live continuity_updated event", handoffLatch.await(4, TimeUnit.SECONDS))

        sseCall.cancel()
        readerThread.join(2000)

        val sseText = synchronized(frames) { frames.toString() }
        assertTrue(sseText.contains("event: brain_event"))
        assertTrue(sseText.contains("continuity_updated"))
        assertTrue(sseText.contains("Phase 3 Live Sync"))
    }

    @Test
    fun tokenSavingMcpNeedleSearchSliceAndBatchEnforceBudgetAndScopeIsolation() = runBlocking {
        val fillerParagraph = "Routine operational boilerplate describing historical deployment logs, " +
            "network telemetry retries, disk checkpoints, and archival retention schedules across regional clusters. ".repeat(14)

        val haystackMarkdown = buildString {
            appendLine("# Platform Engineering Runbook")
            appendLine()
            appendLine("## Legacy Migration Notes")
            appendLine(fillerParagraph)
            appendLine()
            appendLine("## Secret Vault Tuning")
            appendLine("- Primary cipher: AES-256-GCM with PBKDF2 120k iterations.")
            appendLine("- Critical calibration needle: quantum-flux-7741 enables zero-downtime key rotation.")
            appendLine()
            appendLine("## Archival Diagnostics")
            appendLine(fillerParagraph)
        }

        val (haystackDoc, _) = store.saveKnowledgeRecord(
            projectId = "alpha",
            folder = "/runbooks",
            category = "ops",
            title = "Platform Engineering Runbook",
            content = haystackMarkdown,
            type = KnowledgeType.DOCUMENT,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 0.95f,
            tags = listOf("vault", "ops")
        )
        val (secondAlphaDoc, _) = store.saveKnowledgeRecord(
            projectId = "alpha",
            folder = "/runbooks",
            category = "ops",
            title = "Secondary Cluster Checklist",
            content = "# Checklist\n\n$fillerParagraph\n\nMentions quantum-flux-7741 briefly in staging notes.",
            type = KnowledgeType.DOCUMENT,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 0.85f,
            tags = listOf("ops")
        )
        val (secretDoc, _) = store.saveKnowledgeRecord(
            projectId = "secret-finance",
            folder = "/private",
            category = "finance",
            title = "Confidential Payroll Override",
            content = "# Payroll\nquantum-flux-7741 must never leak to alpha agents.",
            type = KnowledgeType.DOCUMENT,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 1f,
            tags = listOf("finance")
        )

        val alphaAgent = store.createAccessProfile(
            agentName = "Token-Smart OpenCode",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("alpha")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.MCP_STREAMABLE_HTTP
        )

        // 1. INDEX scan: ultra-lean headings only, zero body text, no secret-finance leak
        val (idxCode, idxBody) = postMcp(
            """{"jsonrpc":"2.0","id":101,"method":"tools/call","params":{"name":"needle_search","arguments":{"query":"quantum-flux-7741","detail":"index","max_tokens":220}}}""",
            token = alphaAgent.oneTimePlaintextToken
        )
        assertEquals(200, idxCode)
        assertTrue(idxBody.contains("Platform Engineering Runbook"))
        assertTrue(idxBody.contains("Secret Vault Tuning"))
        assertFalse("Index mode must not dump full boilerplate body", idxBody.contains("Routine operational boilerplate"))
        assertFalse("Scope isolation must hide secret-finance doc", idxBody.contains("Confidential Payroll Override"))

        // 2. SNIPPET needle extraction under strict token budget (with include_stats=true to verify telemetry)
        val (snipCode, snipBody) = postMcp(
            """{"jsonrpc":"2.0","id":102,"method":"tools/call","params":{"name":"needle_search","arguments":{"query":"quantum-flux-7741","detail":"snippet","max_tokens":260,"compact":true,"include_stats":true}}}""",
            token = alphaAgent.oneTimePlaintextToken
        )
        assertEquals(200, snipCode)
        assertTrue("Needle must be extracted cleanly", snipBody.contains("quantum-flux-7741"))
        assertTrue("Section heading provenance must be included", snipBody.contains("Secret Vault Tuning"))
        assertFalse("Unrelated boilerplate must be stripped to save tokens", snipBody.contains("Routine operational boilerplate"))
        assertTrue("Response must report token_budget savings", snipBody.contains("tokens_saved"))

        // 3. Surgical section slice: pull ONLY 'Secret Vault Tuning'
        val (sliceCode, sliceBody) = postMcp(
            """{"jsonrpc":"2.0","id":103,"method":"tools/call","params":{"name":"get_record_slice","arguments":{"id":"${haystackDoc.id}","mode":"section","heading":"Secret Vault Tuning"}}}""",
            token = alphaAgent.oneTimePlaintextToken
        )
        assertEquals(200, sliceCode)
        assertTrue(sliceBody.contains("AES-256-GCM"))
        assertTrue(sliceBody.contains("quantum-flux-7741"))
        assertFalse("Other sections must not be returned", sliceBody.contains("Routine operational boilerplate"))

        // 4. Out-of-scope slice must be denied (403)
        val (deniedSliceCode, _) = postMcp(
            """{"jsonrpc":"2.0","id":104,"method":"tools/call","params":{"name":"get_record_slice","arguments":{"id":"${secretDoc.id}","mode":"outline"}}}""",
            token = alphaAgent.oneTimePlaintextToken
        )
        assertEquals(403, deniedSliceCode)

        // 5. Batch fetch in 1 round-trip enforces scope isolation and token budget
        val (batchCode, batchBody) = postMcp(
            """{"jsonrpc":"2.0","id":105,"method":"tools/call","params":{"name":"batch_get_records","arguments":{"ids":["${haystackDoc.id}","${secondAlphaDoc.id}","${secretDoc.id}"],"detail":"snippet","query":"quantum-flux-7741","max_tokens":200}}}""",
            token = alphaAgent.oneTimePlaintextToken
        )
        assertEquals(200, batchCode)
        assertTrue(batchBody.contains(secretDoc.id)) // listed in unavailable_ids
        assertFalse("Secret content must never leak in batch fetch", batchBody.contains("Confidential Payroll Override"))
        assertTrue(batchBody.contains("quantum-flux-7741"))
    }

    @Test
    fun tokenSavingRestNeedleSliceBatchCompactMarkdownAndMetricsWork() = runBlocking {
        val filler = "Verbose background architecture narrative covering legacy queue shards and metrics pipelines. ".repeat(15)
        val (doc, _) = store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/guides",
            category = "architecture",
            title = "Gateway Latency Guide",
            content = "# Gateway Guide\n\n## Overview\n$filler\n\n## Exact Timeout Setting\nSet keepalive_timeout_ms=4250 for Cloudflare tunnels.\n\n## Appendix\n$filler",
            type = KnowledgeType.DOCUMENT,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 0.92f,
            tags = listOf("gateway", "cloudflare")
        )
        val (hiddenDoc, _) = store.saveKnowledgeRecord(
            projectId = "secret-finance",
            folder = "/private",
            category = "finance",
            title = "Secret Timeout",
            content = "keepalive_timeout_ms=4250 secret finance copy",
            type = KnowledgeType.DOCUMENT,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "manual",
            originatingAgent = "local-user",
            confidence = 1f,
            tags = listOf("finance")
        )

        val restAgent = store.createAccessProfile(
            agentName = "Token-Smart REST Agent",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.REST_API
        )

        // 1. Compact Markdown needle search over REST
        val (mdCode, mdBody, _) = callRest(
            method = "POST",
            path = "/api/v1/search/needle",
            apiKey = restAgent.oneTimePlaintextToken,
            body = """{"query":"keepalive_timeout_ms=4250","detail":"snippet","max_tokens":240,"format":"compact_md"}"""
        )
        assertEquals(200, mdCode)
        assertTrue(mdBody.contains("BRAIN Needle Search"))
        assertTrue(mdBody.contains("keepalive_timeout_ms=4250"))
        assertFalse(mdBody.contains("Verbose background architecture narrative"))
        assertFalse(mdBody.contains("Secret Timeout"))

        // 2. Outline + exact line range slice over REST
        val (outCode, outBody, _) = callRest(
            method = "GET",
            path = "/api/v1/records/${doc.id}/slice?mode=outline",
            apiKey = restAgent.oneTimePlaintextToken
        )
        assertEquals(200, outCode)
        assertTrue(outBody.contains("Exact Timeout Setting"))
        assertFalse(outBody.contains("Verbose background architecture narrative"))

        val (linesCode, linesBody, _) = callRest(
            method = "GET",
            path = "/api/v1/records/${doc.id}/slice?mode=lines&line_start=1&line_end=3",
            apiKey = restAgent.oneTimePlaintextToken
        )
        assertEquals(200, linesCode)
        assertTrue(linesBody.contains("# Gateway Guide"))
        assertTrue(linesBody.contains("\"line_end\":3"))

        // 3. Batch fetch in 1 REST call respects scope isolation
        val (batchCode, batchBody, _) = callRest(
            method = "POST",
            path = "/api/v1/records/batch",
            apiKey = restAgent.oneTimePlaintextToken,
            body = """{"ids":["${doc.id}","${hiddenDoc.id}"],"detail":"index"}"""
        )
        assertEquals(200, batchCode)
        assertTrue(batchBody.contains("\"returned_count\":1"))
        assertFalse(batchBody.contains("Secret Timeout"))

        // 4. Scoped metrics exposes live token_savings telemetry
        val (metricsCode, metricsBody, _) = callRest(
            method = "GET",
            path = "/api/v1/metrics",
            apiKey = restAgent.oneTimePlaintextToken
        )
        assertEquals(200, metricsCode)
        assertTrue(metricsBody.contains("\"token_savings\""))
        assertTrue(metricsBody.contains("\"tokens_saved\""))
    }

    @Test
    fun attachmentsOptimizeDeduplicateAndRoundTripViaBackupAndEncryptedVault() = runBlocking {
        val verboseSvg = buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<!-- Verbose editor comment repeated to verify stripping and GZIP savings -->""")
            appendLine("""<svg xmlns="http://www.w3.org/2000/svg" width="800" height="400">""")
            appendLine("""  <metadata><editor>DiagramTool v9</editor><author>Internal</author></metadata>""")
            repeat(20) { idx ->
                appendLine("""  <!-- padding comment block $idx for high compressibility -->""")
            }
            appendLine("""  <g id="nodes">""")
            appendLine("""    <text x="10" y="20">Zero-Trust Gateway</text>""")
            appendLine("""    <text x="10" y="50">Room FTS4 Vault</text>""")
            appendLine("""  </g>""")
            appendLine("""</svg>""")
        }
        val mermaidText = buildString {
            appendLine("graph TD")
            repeat(15) { i ->
                appendLine("  Service$i[Microservice Node $i] --> Gateway[Zero Trust Auth Gateway]")
            }
        }

        // 1. SVG optimization strips comments/metadata, extracts <text> labels, and compresses via GZIP
        val (svgAtt, svgDedup) = store.saveAttachment(
            rawBytes = verboseSvg.toByteArray(Charsets.UTF_8),
            fileName = "system-architecture.svg",
            originalMimeType = "image/svg+xml",
            kind = AttachmentKind.DIAGRAM,
            projectId = "default",
            caption = "High-level gateway architecture"
        )
        assertFalse(svgDedup)
        assertEquals(AttachmentKind.DIAGRAM, svgAtt.kind)
        assertTrue("SVG must shrink significantly", svgAtt.storedBytes < svgAtt.originalBytes)
        assertTrue("SVG should achieve >=40% savings", svgAtt.savingsPercent >= 40)
        assertTrue(svgAtt.extractedText.contains("Zero-Trust Gateway"))
        assertTrue(svgAtt.extractedText.contains("Room FTS4 Vault"))

        // 2. Identical Mermaid diagram saved twice is content-addressed deduplicated (0 extra disk bytes)
        val (mmd1, dedup1) = store.saveAttachment(
            rawBytes = mermaidText.toByteArray(Charsets.UTF_8),
            fileName = "flow-v1.mmd",
            originalMimeType = "text/plain",
            kind = AttachmentKind.DIAGRAM,
            projectId = "default",
            caption = "Request flow v1"
        )
        val (mmd2, dedup2) = store.saveAttachment(
            rawBytes = mermaidText.toByteArray(Charsets.UTF_8),
            fileName = "flow-copy.mmd",
            originalMimeType = "text/plain",
            kind = AttachmentKind.DIAGRAM,
            projectId = "default",
            caption = "Request flow copy"
        )
        assertFalse(dedup1)
        assertTrue("Identical content must be deduplicated by SHA-256", dedup2)
        assertEquals(mmd1.sha256, mmd2.sha256)
        assertTrue("Mermaid text should be GZIP-compressed", mmd1.storedBytes < mmd1.originalBytes)

        // 3. Export BackupPayload v3 + encrypt as .brainvault -> verify deduplicated attachmentBlobs
        val backupJson = store.exportBackupJson(scope = null)
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val parsedBackup = moshi.adapter(BackupPayload::class.java).fromJson(backupJson)
        assertNotNull(parsedBackup)
        assertEquals(3, parsedBackup!!.schemaVersion)
        assertEquals(3, parsedBackup.attachments.size)
        assertEquals("3 attachments share only 2 unique SHA-256 blobs in backup", 2, parsedBackup.attachmentBlobs.size)

        val encryptedVault = VaultCrypto.encrypt(backupJson, "vault-attachments-pass-2026")
        assertTrue(VaultCrypto.isEncryptedVault(encryptedVault))
        val decryptedJson = VaultCrypto.decrypt(encryptedVault, "vault-attachments-pass-2026")

        // 4. Wipe store & blobs, then restore from decrypted backup and verify exact content integrity
        store.clearAttachmentsAndBlobsForTest()
        assertTrue(store.getAllAttachments().isEmpty())

        val importResult = store.importPortableJson(decryptedJson, defaultProjectId = "default", originatingAgent = "test")
        assertTrue(importResult.success)
        assertEquals(3, store.getAllAttachments().size)

        val restoredMmd = store.getAttachmentById(mmd1.id)
        assertNotNull(restoredMmd)
        val restoredBytes = store.readAttachmentBytes(restoredMmd!!)
        assertNotNull(restoredBytes)
        assertArrayEquals(mermaidText.toByteArray(Charsets.UTF_8), restoredBytes)
    }

    @Test
    fun mcpAndRestAttachmentEndpointsEnforceScopeTokenSavingsAndRawDownload() = runBlocking {
        // Seed a confidential attachment in "secret-finance"
        val (secretAtt, _) = store.saveAttachment(
            rawBytes = "CONFIDENTIAL,REVENUE,9999999\n".repeat(10).toByteArray(Charsets.UTF_8),
            fileName = "q4-revenue.csv",
            originalMimeType = "text/csv",
            kind = AttachmentKind.DOCUMENT_FILE,
            projectId = "secret-finance",
            caption = "Confidential revenue table"
        )

        val alphaProfile = store.createAccessProfile(
            agentName = "Alpha Multimodal Agent",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions + Permission.DELETE_DOCUMENTS,
            scope = ScopeRestriction(allowedProjects = setOf("alpha")),
            limits = AccessLimits(
                allowedCidrs = listOf("127.0.0.1/32"),
                maxWriteBytes = 64 * 1024,
                requireApprovalForDestructive = true
            ),
            expiresAt = null,
            allowedProtocol = AccessProtocol.BOTH
        )

        // 1. MCP attach_file inside allowed project "alpha" succeeds and compresses
        val sampleDiagram = "graph LR; Client-->EdgeProxy; EdgeProxy-->BrainHost; ".repeat(8)
        val (attachCode, attachBody) = postMcp(
            """{"jsonrpc":"2.0","id":101,"method":"tools/call","params":{"name":"attach_file","arguments":{"file_name":"edge.mmd","project_id":"alpha","kind":"DIAGRAM","caption":"Edge proxy topology","content_text":"$sampleDiagram"}}}""",
            token = alphaProfile.oneTimePlaintextToken
        )
        assertEquals(200, attachCode)
        assertTrue(attachBody.contains("edge.mmd"))
        assertTrue(attachBody.contains("savings_percent"))

        val alphaAtt = store.getAllAttachments(projectId = "alpha").first()

        // 2. MCP list_attachments enforces scope (sees alpha, NEVER sees secret-finance)
        val (listCode, listBody) = postMcp(
            """{"jsonrpc":"2.0","id":102,"method":"tools/call","params":{"name":"list_attachments","arguments":{}}}""",
            token = alphaProfile.oneTimePlaintextToken
        )
        assertEquals(200, listCode)
        assertTrue(listBody.contains("edge.mmd"))
        assertFalse(listBody.contains("q4-revenue.csv"))

        // 3. MCP get_attachment defaults to token-saving metadata + extracted_text (omits base64)
        val (metaCode, metaBody) = postMcp(
            """{"jsonrpc":"2.0","id":103,"method":"tools/call","params":{"name":"get_attachment","arguments":{"id":"${alphaAtt.id}"}}}""",
            token = alphaProfile.oneTimePlaintextToken
        )
        assertEquals(200, metaCode)
        assertTrue(metaBody.contains("EdgeProxy"))
        assertTrue(metaBody.contains("token_saving_hint"))
        assertFalse("Default get_attachment must omit content_base64 to save tokens", metaBody.contains("content_base64"))

        // 3b. Opt-in include_data=true delivers base64 payload on demand
        val (dataCode, dataBody) = postMcp(
            """{"jsonrpc":"2.0","id":1031,"method":"tools/call","params":{"name":"get_attachment","arguments":{"id":"${alphaAtt.id}","include_data":true}}}""",
            token = alphaProfile.oneTimePlaintextToken
        )
        assertEquals(200, dataCode)
        assertTrue(dataBody.contains("content_base64"))

        // 4. Cross-project MCP get_attachment & REST /raw download blocked with 403
        val (crossMcpCode, _) = postMcp(
            """{"jsonrpc":"2.0","id":104,"method":"tools/call","params":{"name":"get_attachment","arguments":{"id":"${secretAtt.id}"}}}""",
            token = alphaProfile.oneTimePlaintextToken
        )
        assertEquals(403, crossMcpCode)

        val (crossRawCode, _, _) = callRest(
            method = "GET",
            path = "/api/v1/attachments/${secretAtt.id}/raw",
            apiKey = alphaProfile.oneTimePlaintextToken
        )
        assertEquals(403, crossRawCode)

        // 5. Authorized REST GET /api/v1/attachments/{id}/raw returns decompressed original bytes
        val (rawCode, rawBody, _) = callRest(
            method = "GET",
            path = "/api/v1/attachments/${alphaAtt.id}/raw",
            apiKey = alphaProfile.oneTimePlaintextToken
        )
        assertEquals(200, rawCode)
        assertEquals(sampleDiagram, rawBody)

        // 6. Destructive DELETE /api/v1/attachments/{id} is blocked when requireApprovalForDestructive=true
        val (delCode, _, _) = callRest(
            method = "DELETE",
            path = "/api/v1/attachments/${alphaAtt.id}",
            apiKey = alphaProfile.oneTimePlaintextToken
        )
        assertEquals(403, delCode)
    }

    @Test
    fun multiLlmConnectionKitsGenerateValidConfigsAndKeepQrCredentialFree() {
        val config = ServerConfig(
            port = 8765,
            publicProxyBaseUrl = "https://brain.example.trycloudflare.com/"
        )
        val diag = NetworkDiagnosticsInfo(
            loopbackAddress = "127.0.0.1",
            lanAddresses = listOf("192.168.1.44"),
            tailscaleAddress = "100.88.12.9",
            tailscaleDetected = true,
            vpnActive = true,
            vpnConflictWarning = null,
            batteryOptimizationIgnored = true
        )

        // 1. Route resolution works cleanly across Cloudflare Public HTTPS, Tailscale, and LAN
        val publicBundle = ClientConnectionKitGenerator.resolveEndpointBundle(NetworkMethod.PUBLIC_HTTPS, diag, config)
        assertTrue(publicBundle.isConfigured)
        assertEquals("https://brain.example.trycloudflare.com/mcp", publicBundle.mcpEndpoint)
        assertEquals("https://brain.example.trycloudflare.com/api/v1", publicBundle.restBaseUrl)

        val tailscaleBundle = ClientConnectionKitGenerator.resolveEndpointBundle(NetworkMethod.TAILSCALE, diag, config)
        assertTrue(tailscaleBundle.isConfigured)
        assertEquals("http://100.88.12.9:8765/mcp", tailscaleBundle.mcpEndpoint)

        val lanBundle = ClientConnectionKitGenerator.resolveEndpointBundle(NetworkMethod.LOCAL_NETWORK, diag, config)
        assertTrue(lanBundle.isConfigured)
        assertEquals("http://192.168.1.44:8765/api/v1", lanBundle.restBaseUrl)

        // 2. Protocol filtering shows only compatible client kits
        val mcpOnlyTargets = ClientConnectionKitGenerator.availableTargets(AccessProtocol.MCP_STREAMABLE_HTTP)
        assertTrue(LlmClientTarget.CLAUDE_DESKTOP in mcpOnlyTargets)
        assertTrue(LlmClientTarget.CURSOR in mcpOnlyTargets)
        assertTrue(LlmClientTarget.OPENCODE in mcpOnlyTargets)
        assertTrue(LlmClientTarget.GEMINI_CLI in mcpOnlyTargets)
        assertFalse(LlmClientTarget.CHATGPT_ACTIONS in mcpOnlyTargets)

        val restOnlyTargets = ClientConnectionKitGenerator.availableTargets(AccessProtocol.REST_API)
        assertTrue(LlmClientTarget.CHATGPT_ACTIONS in restOnlyTargets)
        assertTrue(LlmClientTarget.REST_CURL in restOnlyTargets)
        assertFalse(LlmClientTarget.CURSOR in restOnlyTargets)

        val bothTargets = ClientConnectionKitGenerator.availableTargets(AccessProtocol.BOTH)
        assertEquals(LlmClientTarget.entries.size, bothTargets.size)

        // 3. Generate every client kit with a real-shaped one-time token and verify contents + QR zero-trust invariant
        val liveToken = "brn_live_9999999999abcdef1234567890"
        val kits = LlmClientTarget.entries.associateWith { target ->
            ClientConnectionKitGenerator.buildKit(
                target = target,
                mcpEndpoint = publicBundle.mcpEndpoint,
                restBaseUrl = publicBundle.restBaseUrl,
                apiKeyOrPlaceholder = liveToken,
                agentName = "Nova Companion",
                allowedProtocol = AccessProtocol.BOTH
            )
        }

        // Verify client-specific structures
        assertTrue(kits[LlmClientTarget.CLAUDE_DESKTOP]!!.configSnippet.contains("mcp-remote"))
        assertTrue(kits[LlmClientTarget.CLAUDE_DESKTOP]!!.configSnippet.contains("Authorization: Bearer $liveToken"))
        assertTrue(kits[LlmClientTarget.CLAUDE_CODE]!!.configSnippet.contains("claude mcp add --transport http"))
        assertTrue(kits[LlmClientTarget.CURSOR]!!.configSnippet.contains("\"url\": \"${publicBundle.mcpEndpoint}\""))
        assertTrue(kits[LlmClientTarget.OPENCODE]!!.configSnippet.contains("\"type\": \"remote\""))
        assertTrue(kits[LlmClientTarget.GEMINI_CLI]!!.configSnippet.contains("\"httpUrl\": \"${publicBundle.mcpEndpoint}\""))
        assertTrue(kits[LlmClientTarget.CHATGPT_ACTIONS]!!.configSnippet.contains("${publicBundle.restBaseUrl}/openapi.json"))
        assertTrue(kits[LlmClientTarget.CHATGPT_ACTIONS]!!.configSnippet.contains("X-API-Key"))
        assertTrue(kits[LlmClientTarget.REST_CURL]!!.configSnippet.contains("/search/needle"))
        assertTrue(kits[LlmClientTarget.WAKE_UP_PROMPT]!!.configSnippet.contains("needle_search"))

        // Zero-trust invariant: EVERY kit's QR payload must be strictly credential-free & valid for QrCodeGenerator
        kits.values.forEach { kit ->
            assertFalse("QR payload for ${kit.target} must NEVER contain brn_live_ token", kit.qrSafeUrl.contains("brn_live_"))
            val matrix = QrCodeGenerator.encodeSafeEndpoint(kit.qrSafeUrl)
            assertTrue("QR matrix for ${kit.target} should be non-empty", matrix.size >= 21)
        }
    }

    @Test
    fun audit360P0P1P2TokenEfficiencySecurityAndSpecComplianceWork() = runBlocking {
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val mapType = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
        val mapAdapter = moshi.adapter<Map<String, Any?>>(mapType)

        fun extractToolText(rpcBody: String): String {
            val root = mapAdapter.fromJson(rpcBody) ?: error("Invalid JSON: $rpcBody")
            @Suppress("UNCHECKED_CAST")
            val result = root["result"] as? Map<String, Any?> ?: error("Missing result in: $rpcBody")
            @Suppress("UNCHECKED_CAST")
            val content = result["content"] as? List<Map<String, Any?>> ?: error("Missing content in: $rpcBody")
            return content.first()["text"] as String
        }

        val devAgent = store.createAccessProfile(
            agentName = "Audit Dev Agent",
            preset = PermissionPreset.DEVELOPMENT_AGENT,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.DEVELOPMENT_AGENT.defaultPermissions + Permission.BACKUP,
            scope = ScopeRestriction(allowedProjects = setOf("default")),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32"), maxRetrievalItems = 25),
            expiresAt = null,
            allowedProtocol = AccessProtocol.MCP_STREAMABLE_HTTP
        )
        val adminAgent = store.createAccessProfile(
            agentName = "Audit Admin",
            preset = PermissionPreset.FULL_ACCESS,
            networkMethod = NetworkMethod.LOCAL_NETWORK,
            permissions = PermissionPreset.FULL_ACCESS.defaultPermissions,
            scope = ScopeRestriction(allowedProjects = emptySet()),
            limits = AccessLimits(allowedCidrs = listOf("127.0.0.1/32")),
            expiresAt = null,
            allowedProtocol = AccessProtocol.MCP_STREAMABLE_HTTP
        )
        val token = devAgent.oneTimePlaintextToken

        // === P0-1 & P1-2: Initialize integer ID, tiny instructions (<600 chars), session minting, lean tools/list (<1500 tok) ===
        val initReq = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer $token")
            .post("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""".toRequestBody(jsonMedia))
            .build()
        val (initCode, initBody, sessionId) = http.newCall(initReq).execute().use { resp ->
            Triple(resp.code, resp.body?.string().orEmpty(), resp.header("Mcp-Session-Id"))
        }
        assertEquals(200, initCode)
        assertNotNull("initialize must mint Mcp-Session-Id", sessionId)
        assertTrue("JSON-RPC id must serialize as integer 1, not 1.0: $initBody", initBody.contains("\"id\":1,") || initBody.contains("\"id\":1}"))
        assertFalse("JSON-RPC id must NEVER serialize as 1.0", initBody.contains("\"id\":1.0"))

        val initMap = mapAdapter.fromJson(initBody)!!
        @Suppress("UNCHECKED_CAST")
        val initInstructions = (initMap["result"] as Map<String, Any?>)["instructions"] as String
        assertTrue("initialize.instructions must be < 600 chars, was ${initInstructions.length}", initInstructions.length < 600)

        val (toolsCode, toolsBody) = postMcp("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""", token)
        assertEquals(200, toolsCode)
        val totalFixedTokens = (toolsBody.length + initInstructions.length) / 4
        assertTrue("P0-1: Default tools/list + instructions must be < 1500 tokens, was $totalFixedTokens tok (tools=${toolsBody.length} chars)", totalFixedTokens < 1500)
        assertFalse("Default dev profile should hide admin backup tool in tools/list", toolsBody.contains("\"name\":\"backup\""))

        val (adminToolsCode, adminToolsBody) = postMcp("""{"jsonrpc":"2.0","id":3,"method":"tools/list"}""", adminAgent.oneTimePlaintextToken)
        assertEquals(200, adminToolsCode)
        assertTrue("FULL_ADMIN profile must expose full tool catalog including backup", adminToolsBody.contains("\"name\":\"backup\""))

        // === P0-2: O(1) Token-Bounded wake_up even with 40 large records ===
        val bigFiller = "Long architectural specification paragraph describing internal pipelines and telemetry metrics. ".repeat(8)
        repeat(40) { i ->
            store.saveKnowledgeRecord(
                projectId = "default",
                folder = "/specs",
                category = "spec",
                title = "System Spec #$i",
                content = "# Spec $i\n\n## Details\n$bigFiller\nUNIQUE_MARKER_NEVER_INLINE_$i",
                type = KnowledgeType.DOCUMENT,
                epistemicStatus = EpistemicStatus.VERIFIED_FACT,
                source = "audit",
                originatingAgent = "local",
                confidence = 0.9f,
                tags = listOf("spec")
            )
        }
        val (wakeCode, wakeBody) = postMcp(
            """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"wake_up","arguments":{"max_tokens":600}}}""",
            token
        )
        assertEquals(200, wakeCode)
        val wakeText = extractToolText(wakeBody)
        val wakeTokens = wakeText.length / 4
        assertTrue("P0-2: wake_up must stay <= 800 tokens even with 40 large records, was $wakeTokens tok (${wakeText.length} chars)", wakeTokens <= 800)
        assertFalse("P0-2: wake_up must NEVER inline raw full document bodies", wakeText.contains("UNIQUE_MARKER_NEVER_INLINE_"))

        // === P0-3 & P0-4: Seed technical docs, verify wire-level max_tokens (50, 150, 400) & zero false positives ===
        val (targetRec, _) = store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/architecture",
            category = "architecture",
            title = "Gateway Encryption Architecture",
            content = "# Gateway Encryption\n\n## Key Rotation\nRotate AES-256-GCM keys via Android Keystore using cipher-token-9981 every 30 days.\n\n## Rate Limits\nApply token bucket limiter per API key.\n\n## Linked Docs\nSee [[TLS Certificate Guide]].",
            type = KnowledgeType.DOCUMENT,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "audit",
            originatingAgent = "local",
            confidence = 0.95f,
            tags = listOf("security", "encryption")
        )
        val (linkedRec, _) = store.saveKnowledgeRecord(
            projectId = "default",
            folder = "/architecture",
            category = "architecture",
            title = "TLS Certificate Guide",
            content = "# TLS Certificates\nUse mutual TLS for Cloudflare origin connections.",
            type = KnowledgeType.DOCUMENT,
            epistemicStatus = EpistemicStatus.VERIFIED_FACT,
            source = "audit",
            originatingAgent = "local",
            confidence = 0.9f,
            tags = listOf("tls")
        )
        store.linkEntities(targetRec.id, linkedRec.id, "mentions", 1f, "wikilink", "local")

        // Verify strict wire-level max_tokens across {50, 150, 400} + stripped telemetry + no echoed 5000-char query
        for (budget in listOf(50, 150, 400)) {
            val (sCode, sBody) = postMcp(
                """{"jsonrpc":"2.0","id":10,"method":"tools/call","params":{"name":"needle_search","arguments":{"query":"cipher-token-9981 encryption rotation","detail":"snippet","max_tokens":$budget}}}""",
                token
            )
            assertEquals(200, sCode)
            val toolText = extractToolText(sBody)
            val actualTokens = toolText.length / 4.0
            assertTrue(
                "P0-3: needle_search(max_tokens=$budget) exceeded 1.1x wire ceiling: actual=$actualTokens tok (${toolText.length} chars) -> $toolText",
                actualTokens <= budget * 1.1
            )
            assertFalse("P0-3: Telemetry fields must be omitted by default", toolText.contains("tokens_saved"))
            assertFalse("P0-3: semantic_used must be omitted by default", toolText.contains("semantic_used"))
        }

        val longQuery = "cipher-token-9981 " + "padding ".repeat(600)
        val (longCode, longBody) = postMcp(
            """{"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"needle_search","arguments":{"query":"$longQuery","detail":"snippet","max_tokens":150}}}""",
            token
        )
        assertEquals(200, longCode)
        assertTrue("P0-3: Huge 5000-char query must NOT be echoed back", extractToolText(longBody).length <= 660)

        // P0-4: Irrelevant query, empty, whitespace, and SQL gibberish MUST return 0 results
        for (noiseQuery in listOf(
            "recipes for chocolate sourdough banana bread",
            "",
            "    ",
            "'; DROP TABLE records; --"
        )) {
            val escaped = noiseQuery.replace("\"", "\\\"")
            val (nCode, nBody) = postMcp(
                """{"jsonrpc":"2.0","id":12,"method":"tools/call","params":{"name":"needle_search","arguments":{"query":"$escaped","detail":"snippet","max_tokens":200}}}""",
                token
            )
            assertEquals(200, nCode)
            val txt = extractToolText(nBody)
            assertTrue("P0-4: Noise query '$noiseQuery' must return empty results, got: $txt", txt.contains("\"results\":[]"))
        }

        // P0-4: Exact marker & single-char typo still rank targetRec #1 cleanly
        val (typoCode, typoBody) = postMcp(
            """{"jsonrpc":"2.0","id":13,"method":"tools/call","params":{"name":"needle_search","arguments":{"query":"encrypton rotaton keystoe","detail":"index","max_tokens":300}}}""",
            token
        )
        assertEquals(200, typoCode)
        assertTrue("P0-4: Typo-tolerant query should still find Gateway Encryption Architecture", extractToolText(typoBody).contains(targetRec.id))

        // === P0-5: resources/read project-scope isolation + static resources/list + resources/templates/list ===
        val (resListCode, resListBody) = postMcp("""{"jsonrpc":"2.0","id":14,"method":"resources/list"}""", token)
        assertEquals(200, resListCode)
        assertFalse("P0-5: resources/list must NOT enumerate per-record UUIDs", resListBody.contains(targetRec.id))
        assertTrue(resListBody.contains("brain://identity/bootstrap"))

        val (tplCode, tplBody) = postMcp("""{"jsonrpc":"2.0","id":15,"method":"resources/templates/list"}""", token)
        assertEquals(200, tplCode)
        assertTrue("P0-5: resources/templates/list must advertise brain://{project_id}/{record_id}", tplBody.contains("brain://{project_id}/{record_id}"))

        // Attempting to read a valid 'default' record via an unauthorized project prefix MUST return 403!
        val (badProjReadCode, _) = postMcp(
            """{"jsonrpc":"2.0","id":16,"method":"resources/read","params":{"uri":"brain://secret_other_project/${targetRec.id}"}}""",
            token
        )
        assertEquals("P0-5 Security: resources/read with unauthorized project URI must return 403", 403, badProjReadCode)

        val (goodReadCode, goodReadBody) = postMcp(
            """{"jsonrpc":"2.0","id":17,"method":"resources/read","params":{"uri":"brain://default/${targetRec.id}"}}""",
            token
        )
        assertEquals(200, goodReadCode)
        assertTrue(goodReadBody.contains("cipher-token-9981"))

        // === P1-1: Actionable detect_conflicts + resolve_conflict ===
        val (c1Code, c1Body) = postMcp(
            """{"jsonrpc":"2.0","id":18,"method":"tools/call","params":{"name":"remember","arguments":{"title":"Cache TTL Policy","content":"Always enable Redis cache with TTL 300 seconds for sessions.","type":"decision","project_id":"default"}}}""",
            token
        )
        assertEquals(200, c1Code)
        val recAId = mapAdapter.fromJson(extractToolText(c1Body))!!["record_id"] as String

        val (c2Code, c2Body) = postMcp(
            """{"jsonrpc":"2.0","id":19,"method":"tools/call","params":{"name":"remember","arguments":{"title":"Cache TTL Policy","content":"Never enable Redis cache for sessions; disable Redis cache completely.","type":"decision","project_id":"default"}}}""",
            token
        )
        assertEquals(200, c2Code)
        val recBId = mapAdapter.fromJson(extractToolText(c2Body))!!["record_id"] as String

        val (detCode, detBody) = postMcp(
            """{"jsonrpc":"2.0","id":20,"method":"tools/call","params":{"name":"detect_conflicts","arguments":{}}}""",
            token
        )
        assertEquals(200, detCode)
        val detMap = mapAdapter.fromJson(extractToolText(detBody))!!
        @Suppress("UNCHECKED_CAST")
        val conflictList = detMap["conflicts"] as List<Map<String, Any?>>
        assertTrue("P1-1: detect_conflicts must return actionable conflict pairs", conflictList.isNotEmpty())
        val firstConflict = conflictList.first()
        val conflictId = firstConflict["conflict_id"] as String
        assertTrue(firstConflict["record_a_id"] != null && firstConflict["record_b_id"] != null)

        val (resConfCode, resConfBody) = postMcp(
            """{"jsonrpc":"2.0","id":21,"method":"tools/call","params":{"name":"resolve_conflict","arguments":{"conflict_id":"$conflictId","winning_record_id":"$recBId","merged_content":"Redis cache is disabled for sessions by policy v2.","reason":"Security review approved v2"}}}""",
            token
        )
        assertEquals(200, resConfCode)
        val resConfText = extractToolText(resConfBody)
        assertTrue(resConfText.contains("RESOLVED_KEEP_PRIMARY"))
        assertTrue(resConfText.contains("\"superseded_record_id\":\"$recAId\""))
        assertEquals(0, store.getOpenConflicts().size)

        // === P1-2: Session termination (DELETE -> 404 on reuse & bogus session -> 404) + Validation error -> HTTP 200 isError=true ===
        val (valErrCode, valErrBody) = postMcp(
            """{"jsonrpc":"2.0","id":22,"method":"tools/call","params":{"name":"extract_memories","arguments":{}}}""",
            token
        )
        assertEquals("P1-2: Validation error must return HTTP 200 MCP tool error, NOT 500", 200, valErrCode)
        assertTrue("P1-2: Validation error must set isError=true: $valErrBody", valErrBody.contains("\"isError\":true"))

        // Bogus session ID must return 404
        val bogusReq = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer $token")
            .header("Mcp-Session-Id", "00000000-0000-0000-0000-000000000000")
            .post("""{"jsonrpc":"2.0","id":23,"method":"ping"}""".toRequestBody(jsonMedia))
            .build()
        val bogusCode = http.newCall(bogusReq).execute().use { it.code }
        assertEquals("P1-2: Unknown Mcp-Session-Id must return HTTP 404", 404, bogusCode)

        // DELETE active session -> 200, then reusing it -> 404
        val delReq = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer $token")
            .header("Mcp-Session-Id", sessionId!!)
            .delete()
            .build()
        val delCode = http.newCall(delReq).execute().use { it.code }
        assertEquals(200, delCode)

        val reuseReq = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer $token")
            .header("Mcp-Session-Id", sessionId)
            .post("""{"jsonrpc":"2.0","id":24,"method":"ping"}""".toRequestBody(jsonMedia))
            .build()
        val reuseCode = http.newCall(reuseReq).execute().use { it.code }
        assertEquals("P1-2: Terminated Mcp-Session-Id must return HTTP 404 on subsequent requests", 404, reuseCode)

        // === P1-3: get_record_slice missing heading returns found=false + available_headings; paginated export_knowledge ===
        val (missSliceCode, missSliceBody) = postMcp(
            """{"jsonrpc":"2.0","id":25,"method":"tools/call","params":{"name":"get_record_slice","arguments":{"id":"${targetRec.id}","mode":"section","heading":"Nonexistent Section"}}}""",
            token
        )
        assertEquals(200, missSliceCode)
        val missSliceText = extractToolText(missSliceBody)
        assertTrue("P1-3: Missing heading must return found=false", missSliceText.contains("\"found\":false"))
        assertTrue("P1-3: Missing heading must list available_headings", missSliceText.contains("Key Rotation"))

        val (expCode, expBody) = postMcp(
            """{"jsonrpc":"2.0","id":26,"method":"tools/call","params":{"name":"export_knowledge","arguments":{"limit":2,"cursor":0}}}""",
            token
        )
        assertEquals(200, expCode)
        val expText = extractToolText(expBody)
        assertTrue(expText.contains("\"count\":2"))
        assertTrue(expText.contains("\"next_cursor\":2"))
        assertTrue(expText.contains("\"has_more\":true"))

        // === P2-1: Graph-expanded retrieval (include_links=true) ===
        val (linkSearchCode, linkSearchBody) = postMcp(
            """{"jsonrpc":"2.0","id":27,"method":"tools/call","params":{"name":"needle_search","arguments":{"query":"cipher-token-9981","detail":"snippet","max_tokens":400,"include_links":true}}}""",
            token
        )
        assertEquals(200, linkSearchCode)
        val linkSearchText = extractToolText(linkSearchBody)
        assertTrue("P2-1: include_links=true must attach 1-hop WikiLink neighbors", linkSearchText.contains("TLS Certificate Guide"))

        // === P2-2: Superseding demotes stale facts below newer record ===
        val (oldMemCode, oldMemBody) = postMcp(
            """{"jsonrpc":"2.0","id":28,"method":"tools/call","params":{"name":"remember","arguments":{"title":"Billing Provider Selection","content":"Billing provider alpha-pay-77 uses legacy v1 webhooks.","project_id":"default"}}}""",
            token
        )
        assertEquals(200, oldMemCode)
        val oldMemId = mapAdapter.fromJson(extractToolText(oldMemBody))!!["record_id"] as String

        val (newMemCode, newMemBody) = postMcp(
            """{"jsonrpc":"2.0","id":29,"method":"tools/call","params":{"name":"remember","arguments":{"title":"Billing Provider Selection","content":"Billing provider alpha-pay-77 now uses v2 signed webhooks.","project_id":"default","supersedes_id":"$oldMemId"}}}""",
            token
        )
        assertEquals(200, newMemCode)
        val newMemId = mapAdapter.fromJson(extractToolText(newMemBody))!!["record_id"] as String

        val (supSearchCode, supSearchBody) = postMcp(
            """{"jsonrpc":"2.0","id":30,"method":"tools/call","params":{"name":"needle_search","arguments":{"query":"alpha-pay-77 webhooks","detail":"index","max_tokens":300}}}""",
            token
        )
        assertEquals(200, supSearchCode)
        val supMap = mapAdapter.fromJson(extractToolText(supSearchBody))!!
        @Suppress("UNCHECKED_CAST")
        val supResults = supMap["results"] as List<Map<String, Any?>>
        assertTrue("P2-2: Newer superseding record must rank #1 ahead of superseded record", supResults.first()["id"] == newMemId)

        // === P2-3: Structured Handoff Diffing auto-attaches recently written record IDs ===
        val (handoffCode, handoffBody) = postMcp(
            """{"jsonrpc":"2.0","id":31,"method":"tools/call","params":{"name":"save_handoff","arguments":{"session_title":"Audit Wrap","summary":"Completed audit fixes"}}}""",
            token
        )
        assertEquals(200, handoffCode)
        val handoffText = extractToolText(handoffBody)
        assertTrue("P2-3: save_handoff must auto-attach recently mutated record IDs", handoffText.contains(newMemId))
    }
}

private class InMemoryBrainStore(
    private val embedder: LocalNgramEmbeddingProvider,
    private val intelligence: MemoryIntelligenceEngine,
    private val retrieval: HybridRetrievalEngine
) : BrainStore {
    private val projects = mutableListOf(Project("default", "Core Workspace", "Default"))
    private val records = mutableMapOf<String, KnowledgeRecord>()
    private val rels = mutableListOf<EntityRelationship>()
    private val profiles = mutableMapOf<String, AccessProfile>()
    private val agents = mutableMapOf<String, AgentRecord>()
    private val logs = mutableListOf<AuditLogEntry>()
    private val conflicts = mutableListOf<ConflictRecord>()
    private val approvals = mutableMapOf<String, PendingApproval>()
    private val personas = mutableMapOf<String, AgentPersona>()
    private val checkpoints = mutableMapOf<String, SessionCheckpoint>()
    private val attachments = mutableMapOf<String, KnowledgeAttachment>()
    private val blobDir = Files.createTempDirectory("brain_test_blobs_").toFile().apply { deleteOnExit() }
    private val blobStore = AttachmentBlobStore(blobDir)
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    fun clearAttachmentsAndBlobsForTest() {
        attachments.values.map { it.sha256 }.distinct().forEach { blobStore.deleteBlob(it) }
        attachments.clear()
    }

    override suspend fun getAllProjects(): List<Project> = projects.toList()
    override suspend fun getAllRecords(): List<KnowledgeRecord> = records.values.toList()
    override suspend fun getRecordById(id: String): KnowledgeRecord? = records[id]

    override suspend fun saveKnowledgeRecord(
        existingId: String?,
        projectId: String,
        folder: String,
        category: String,
        title: String,
        content: String,
        type: KnowledgeType,
        epistemicStatus: EpistemicStatus,
        source: String,
        originatingAgent: String,
        confidence: Float,
        tags: List<String>,
        changeSummary: String
    ): Pair<KnowledgeRecord, List<ConflictRecord>> {
        val now = System.currentTimeMillis()
        val existing = existingId?.let { records[it] }
        val rec = KnowledgeRecord(
            id = existing?.id ?: UUID.randomUUID().toString(),
            projectId = projectId,
            folder = folder,
            category = category,
            title = title,
            content = content,
            type = type,
            epistemicStatus = epistemicStatus,
            source = source,
            originatingAgent = originatingAgent,
            confidence = confidence,
            tags = tags,
            version = (existing?.version ?: 0) + 1,
            embedding = embedder.embed("$title $content"),
            createdAt = existing?.createdAt ?: now,
            updatedAt = now
        )
        val detected = intelligence.detectConflicts(rec, records.values.toList())
        records[rec.id] = rec
        conflicts += detected

        // Phase 2: Automatic [[WikiLink]] graph linking within the same project
        val wikiTargets = intelligence.extractWikiLinkTargets(content)
        if (wikiTargets.isNotEmpty()) {
            val peerByTitle = records.values
                .filter { it.id != rec.id && it.projectId == rec.projectId }
                .associateBy { it.title.trim().lowercase() }
            wikiTargets.forEach { targetTitle ->
                val target = peerByTitle[targetTitle.lowercase()]
                if (target != null) {
                    val alreadyLinked = rels.any {
                        it.sourceId == rec.id && it.targetId == target.id && it.relationType == "mentions"
                    }
                    if (!alreadyLinked) {
                        rels += EntityRelationship(
                            id = UUID.randomUUID().toString(),
                            sourceId = rec.id,
                            targetId = target.id,
                            relationType = "mentions",
                            weight = 0.9f,
                            metadata = "auto-wikilink",
                            createdBy = originatingAgent
                        )
                    }
                }
            }
        }
        return rec to detected
    }

    override suspend fun deleteKnowledgeRecord(id: String): Boolean = records.remove(id) != null

    override suspend fun linkEntities(
        sourceId: String,
        targetId: String,
        relationType: String,
        weight: Float,
        metadata: String,
        createdBy: String
    ): EntityRelationship {
        val r = EntityRelationship(UUID.randomUUID().toString(), sourceId, targetId, relationType, weight, metadata, createdBy)
        rels += r
        return r
    }

    override suspend fun getRelationships(recordId: String?): List<EntityRelationship> =
        if (recordId == null) rels.toList() else rels.filter { it.sourceId == recordId || it.targetId == recordId }

    override suspend fun hybridSearch(
        query: String,
        scope: ScopeRestriction?,
        projectId: String?,
        type: KnowledgeType?,
        semanticEnabled: Boolean,
        limit: Int
    ): List<HybridSearchResult> {
        val ftsHits = records.values.filter {
            it.title.contains(query, true) || it.content.contains(query, true)
        }.map { it.id }.toSet()
        return retrieval.rank(query, records.values.toList(), ftsHits, rels, scope, projectId, type, semanticEnabled, limit)
    }

    override suspend fun getAllAccessProfiles(): List<AccessProfile> = profiles.values.toList()

    override suspend fun createAccessProfile(
        agentName: String,
        preset: PermissionPreset,
        networkMethod: NetworkMethod,
        permissions: Set<Permission>,
        scope: ScopeRestriction,
        limits: AccessLimits,
        expiresAt: Long?,
        allowedProtocol: AccessProtocol
    ): CreatedProfileResult {
        val tok = TokenCrypto.generateAccessToken()
        val p = AccessProfile(
            id = UUID.randomUUID().toString(),
            agentName = agentName,
            preset = preset,
            networkMethod = networkMethod,
            allowedProtocol = allowedProtocol,
            tokenHash = tok.hashHex,
            tokenSalt = tok.saltHex,
            tokenPrefix = tok.displayPrefix,
            permissions = permissions,
            scope = scope,
            limits = limits,
            status = ProfileStatus.ACTIVE,
            expiresAt = expiresAt,
            createdAt = System.currentTimeMillis(),
            lastUsedAt = null,
            lastTool = null,
            readCount = 0,
            writeCount = 0,
            totalRequests = 0
        )
        profiles[p.id] = p
        return CreatedProfileResult(p, tok.plaintext)
    }

    override suspend fun setProfileStatus(id: String, status: ProfileStatus) {
        profiles[id]?.let { profiles[id] = it.copy(status = status) }
    }

    override suspend fun rotateProfileToken(id: String): CreatedProfileResult? {
        val existing = profiles[id] ?: return null
        val tok = TokenCrypto.generateAccessToken()
        val updated = existing.copy(tokenHash = tok.hashHex, tokenSalt = tok.saltHex, tokenPrefix = tok.displayPrefix)
        profiles[id] = updated
        return CreatedProfileResult(updated, tok.plaintext)
    }

    override suspend fun recordProfileUsage(profileId: String, toolName: String?, isWrite: Boolean) {
        profiles[profileId]?.let {
            profiles[profileId] = it.copy(
                lastUsedAt = System.currentTimeMillis(),
                lastTool = toolName,
                readCount = it.readCount + if (!isWrite) 1 else 0,
                writeCount = it.writeCount + if (isWrite) 1 else 0,
                totalRequests = it.totalRequests + 1
            )
        }
    }

    override suspend fun registerOrTouchAgent(
        profile: AccessProfile,
        clientType: String,
        capabilities: List<String>,
        toolName: String?,
        isWrite: Boolean
    ): AgentRecord {
        val a = AgentRecord(profile.id, profile.agentName, clientType, profile.id, profile.status.label, capabilities, System.currentTimeMillis(), toolName, 0, 0)
        agents[profile.id] = a
        return a
    }

    override suspend fun logAudit(
        actor: String,
        profileId: String?,
        action: String,
        toolName: String?,
        resourceId: String?,
        clientIp: String,
        outcome: AuditOutcome,
        reason: String,
        bytesTransferred: Int
    ) {
        logs += AuditLogEntry(
            UUID.randomUUID().toString(),
            System.currentTimeMillis(),
            TokenCrypto.redactSecrets(actor),
            profileId,
            action,
            toolName,
            resourceId,
            clientIp,
            outcome,
            TokenCrypto.redactSecrets(reason),
            bytesTransferred
        )
    }

    override suspend fun getAuditLogsForProfile(profileId: String, limit: Int): List<AuditLogEntry> =
        logs.filter { it.profileId == profileId }.takeLast(limit)

    override suspend fun getOpenConflicts(): List<ConflictRecord> = conflicts.filter { it.status == ConflictStatus.OPEN }

    override suspend fun resolveConflict(conflictId: String, status: ConflictStatus) {
        val idx = conflicts.indexOfFirst { it.id == conflictId }
        if (idx >= 0) {
            conflicts[idx] = conflicts[idx].copy(status = status)
        }
    }

    override suspend fun runConsolidation(projectId: String?, actor: String): KnowledgeRecord =
        saveKnowledgeRecord(null, projectId ?: "default", "/consolidations", "summary", "Brief", intelligence.buildConsolidationSummary(records.values.toList()), KnowledgeType.CONVERSATION_SUMMARY, EpistemicStatus.VERIFIED_FACT, "local", actor, 1f, emptyList(), "Consolidate").first

    override suspend fun scanAllConflicts(): List<ConflictRecord> = conflicts.toList()
    override fun exportRecordAsMarkdown(record: KnowledgeRecord): String = KnowledgeTransferCodec.exportRecordMarkdown(record)
    override suspend fun exportMarkdownBundle(scope: ScopeRestriction?, projectId: String?): String {
        val filtered = records.values.filter { rec ->
            (scope == null || scope.permitsRecord(rec)) && (projectId == null || rec.projectId == projectId)
        }
        return KnowledgeTransferCodec.exportMarkdownBundle(filtered)
    }

    override suspend fun exportBackupJson(scope: ScopeRestriction?): String {
        val scopedProjects = projects.filter { scope == null || scope.allowedProjects.isEmpty() || it.id in scope.allowedProjects }
        val scopedRecords = records.values.filter { scope == null || scope.permitsRecord(it) }
        val recIds = scopedRecords.map { it.id }.toSet()
        val scopedRels = rels.filter { it.sourceId in recIds || it.targetId in recIds || scope == null }
        val scopedPersonas = personas.values.filter { scope == null || scope.allowedProjects.isEmpty() || it.projectId in scope.allowedProjects }
        val scopedCheckpoints = checkpoints.values.filter { scope == null || scope.allowedProjects.isEmpty() || it.projectId in scope.allowedProjects }
        val scopedAttachments = attachments.values.filter { att ->
            (scope == null || scope.allowedProjects.isEmpty() || att.projectId in scope.allowedProjects) &&
                (att.recordId == null || scope == null || att.recordId in recIds)
        }
        val encoder = Base64.getEncoder()
        val blobs = linkedMapOf<String, String>()
        scopedAttachments.map { it.sha256 }.distinct().forEach { sha ->
            blobStore.readRawStoredBytes(sha)?.let { blobs[sha] = encoder.encodeToString(it) }
        }
        val mapAdapter = moshi.adapter<Map<String, Any>>(
            Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
        )
        val canonical = mapAdapter.toJson(
            mapOf(
                "projects" to scopedProjects.size,
                "records" to scopedRecords.map { "${it.id}:${it.version}:${it.updatedAt}" },
                "relationships" to scopedRels.map { it.id },
                "personas" to scopedPersonas.map { "${it.id}:${it.updatedAt}" },
                "checkpoints" to scopedCheckpoints.map { "${it.id}:${it.createdAt}" },
                "attachments" to scopedAttachments.map { "${it.id}:${it.sha256}:${it.storedBytes}" }
            )
        )
        val payload = BackupPayload(
            schemaVersion = 3,
            exportedAt = System.currentTimeMillis(),
            checksumSha256 = TokenCrypto.sha256Hex(canonical),
            projects = scopedProjects,
            records = scopedRecords,
            relationships = scopedRels,
            versions = emptyList(),
            personas = scopedPersonas,
            checkpoints = scopedCheckpoints,
            attachments = scopedAttachments,
            attachmentBlobs = blobs
        )
        return moshi.adapter(BackupPayload::class.java).toJson(payload)
    }

    override suspend fun importMarkdownContent(
        rawMarkdown: String,
        defaultProjectId: String,
        originatingAgent: String,
        fallbackTitle: String
    ): ImportResult {
        val parsed = KnowledgeTransferCodec.parseMarkdownBundle(rawMarkdown, defaultProjectId, fallbackTitle)
        var conflictCount = 0
        parsed.forEach { item ->
            val (_, detected) = saveKnowledgeRecord(
                projectId = item.projectId,
                folder = item.folder,
                category = item.category,
                title = item.title,
                content = item.content,
                type = item.type,
                epistemicStatus = item.epistemicStatus,
                source = item.source,
                originatingAgent = originatingAgent,
                confidence = item.confidence,
                tags = item.tags,
                changeSummary = "Imported Markdown"
            )
            conflictCount += detected.size
        }
        return ImportResult(true, parsed.size, conflictCount, "markdown", "Imported ${parsed.size} Markdown record(s).")
    }

    override suspend fun importPortableJson(
        rawJson: String,
        defaultProjectId: String,
        originatingAgent: String
    ): ImportResult {
        if (rawJson.contains("\"checksumSha256\"")) {
            val payload = moshi.adapter(BackupPayload::class.java).fromJson(rawJson)
                ?: return ImportResult(false, 0, 0, "json", "Invalid backup payload")
            val decoder = Base64.getDecoder()
            payload.attachmentBlobs.forEach { (sha, b64) ->
                blobStore.writeRawStoredBytes(sha, decoder.decode(b64))
            }
            payload.records.forEach { records[it.id] = it }
            payload.personas.forEach { personas[it.id] = it }
            payload.checkpoints.forEach { checkpoints[it.id] = it }
            payload.attachments.forEach { attachments[it.id] = it }
            return ImportResult(true, payload.records.size + payload.attachments.size, 0, "backup-v3", "Restored snapshot v${payload.schemaVersion}")
        }
        val parsed = KnowledgeTransferCodec.parsePortableJson(rawJson, defaultProjectId)
        var conflictCount = 0
        parsed.forEach { item ->
            val (_, detected) = saveKnowledgeRecord(
                projectId = item.projectId,
                folder = item.folder,
                category = item.category,
                title = item.title,
                content = item.content,
                type = item.type,
                epistemicStatus = item.epistemicStatus,
                source = item.source,
                originatingAgent = originatingAgent,
                confidence = item.confidence,
                tags = item.tags,
                changeSummary = "Imported JSON"
            )
            conflictCount += detected.size
        }
        return ImportResult(true, parsed.size, conflictCount, "json", "Imported ${parsed.size} JSON record(s).")
    }

    override suspend fun queueDestructiveApproval(
        profile: AccessProfile,
        protocol: String,
        action: String,
        targetRecord: KnowledgeRecord,
        reason: String,
        clientIp: String
    ): PendingApproval {
        val item = PendingApproval(
            id = UUID.randomUUID().toString(),
            profileId = profile.id,
            agentName = profile.agentName,
            protocol = protocol,
            action = action,
            targetRecordId = targetRecord.id,
            targetRecordTitle = targetRecord.title,
            reason = reason,
            clientIp = clientIp,
            status = ApprovalStatus.PENDING,
            requestedAt = System.currentTimeMillis(),
            resolvedAt = null
        )
        approvals[item.id] = item
        return item
    }

    override suspend fun getApprovalById(id: String): PendingApproval? = approvals[id]

    override suspend fun resolveApproval(id: String, approve: Boolean): PendingApproval? {
        val current = approvals[id] ?: return null
        if (current.status != ApprovalStatus.PENDING) return current
        val nextStatus = if (approve) ApprovalStatus.APPROVED else ApprovalStatus.REJECTED
        if (approve) {
            deleteKnowledgeRecord(current.targetRecordId)
        }
        val updated = current.copy(status = nextStatus, resolvedAt = System.currentTimeMillis())
        approvals[id] = updated
        logAudit(
            actor = "operator",
            profileId = current.profileId,
            action = if (approve) "approval.approved" else "approval.rejected",
            toolName = current.action,
            resourceId = current.targetRecordId,
            clientIp = current.clientIp,
            outcome = if (approve) AuditOutcome.ALLOWED else AuditOutcome.DENIED,
            reason = "Operator ${nextStatus.label.lowercase()} destructive request on '${current.targetRecordTitle}'",
            bytesTransferred = 0
        )
        return updated
    }

    override suspend fun extractAtomicMemories(recordId: String, actor: String): List<KnowledgeRecord> {
        val source = records[recordId] ?: return emptyList()
        val candidates = intelligence.extractAtomicMemories(source)
        val created = mutableListOf<KnowledgeRecord>()
        candidates.forEach { cand ->
            val (saved, _) = saveKnowledgeRecord(
                projectId = source.projectId,
                folder = "/extracted",
                category = source.category,
                title = cand.title,
                content = cand.content,
                type = cand.type,
                epistemicStatus = cand.epistemicStatus,
                source = "extracted:${source.id}",
                originatingAgent = actor,
                confidence = cand.confidence,
                tags = (source.tags + cand.tags).distinct(),
                changeSummary = "Extracted atomic memory from '${source.title}'"
            )
            linkEntities(saved.id, source.id, "extracted_from", 1.0f, "atomic-extraction", actor)
            created += saved
        }
        return created
    }

    override suspend fun findDuplicateCandidates(): List<DuplicateCandidate> =
        intelligence.findDuplicatePairs(records.values.toList())

    override suspend fun mergeDuplicates(primaryId: String, duplicateId: String, actor: String): KnowledgeRecord? {
        val primary = records[primaryId] ?: return null
        val duplicate = records[duplicateId] ?: return null
        if (primary.id == duplicate.id) return primary
        val mergedTags = (primary.tags + duplicate.tags).distinct()
        val mergedContent = if (primary.content.contains(duplicate.content.trim(), ignoreCase = true)) {
            primary.content
        } else {
            "${primary.content.trimEnd()}\n\n---\nMerged from '${duplicate.title}':\n${duplicate.content.trim()}"
        }
        val (saved, _) = saveKnowledgeRecord(
            existingId = primary.id,
            projectId = primary.projectId,
            folder = primary.folder,
            category = primary.category,
            title = primary.title,
            content = mergedContent,
            type = primary.type,
            epistemicStatus = primary.epistemicStatus,
            source = primary.source,
            originatingAgent = actor,
            confidence = maxOf(primary.confidence, duplicate.confidence),
            tags = mergedTags,
            changeSummary = "Merged duplicate '${duplicate.title}' (${duplicate.id})"
        )
        // Re-point edges from duplicate to primary
        val updatedRels = rels.map { edge ->
            when {
                edge.sourceId == duplicate.id && edge.targetId != primary.id -> edge.copy(sourceId = primary.id)
                edge.targetId == duplicate.id && edge.sourceId != primary.id -> edge.copy(targetId = primary.id)
                else -> edge
            }
        }.filterNot { it.sourceId == duplicate.id || it.targetId == duplicate.id }
        rels.clear()
        rels.addAll(updatedRels)
        deleteKnowledgeRecord(duplicate.id)
        return saved
    }

    override suspend fun getAllPersonas(): List<AgentPersona> =
        personas.values.sortedWith(compareByDescending<AgentPersona> { it.isActive }.thenByDescending { it.updatedAt })

    override suspend fun getActivePersona(projectId: String?): AgentPersona? {
        val list = getAllPersonas()
        return if (!projectId.isNullOrBlank()) {
            list.firstOrNull { it.projectId == projectId && it.isActive }
                ?: list.firstOrNull { it.projectId == projectId }
                ?: list.firstOrNull { it.isActive }
        } else {
            list.firstOrNull { it.isActive } ?: list.firstOrNull()
        }
    }

    override suspend fun savePersona(persona: AgentPersona): AgentPersona {
        val saved = persona.copy(updatedAt = System.currentTimeMillis())
        if (saved.isActive) {
            personas.keys.toList().forEach { key ->
                personas[key]?.let { personas[key] = it.copy(isActive = false) }
            }
        }
        personas[saved.id] = saved
        return saved
    }

    override suspend fun setActivePersona(id: String) {
        if (!personas.containsKey(id)) return
        personas.keys.toList().forEach { key ->
            personas[key]?.let { personas[key] = it.copy(isActive = (key == id)) }
        }
    }

    override suspend fun deletePersona(id: String): Boolean = personas.remove(id) != null

    override suspend fun getSessionCheckpoints(projectId: String?, limit: Int): List<SessionCheckpoint> =
        checkpoints.values
            .filter { projectId.isNullOrBlank() || it.projectId == projectId }
            .sortedByDescending { it.createdAt }
            .take(limit)

    override suspend fun saveSessionCheckpoint(checkpoint: SessionCheckpoint): SessionCheckpoint {
        checkpoints[checkpoint.id] = checkpoint
        return checkpoint
    }

    override suspend fun deleteSessionCheckpoint(id: String): Boolean = checkpoints.remove(id) != null

    override suspend fun getAllAttachments(projectId: String?, recordId: String?): List<KnowledgeAttachment> =
        attachments.values
            .filter { (projectId.isNullOrBlank() || it.projectId == projectId) && (recordId.isNullOrBlank() || it.recordId == recordId) }
            .sortedByDescending { it.createdAt }

    override suspend fun getAttachmentById(id: String): KnowledgeAttachment? = attachments[id]

    override suspend fun saveAttachment(
        rawBytes: ByteArray,
        fileName: String,
        originalMimeType: String,
        kind: AttachmentKind,
        projectId: String,
        recordId: String?,
        caption: String,
        tags: List<String>
    ): Pair<KnowledgeAttachment, Boolean> {
        val resolvedKind = AttachmentBlobStore.inferKind(fileName, originalMimeType, kind)
        val opt = blobStore.optimizeAndStore(rawBytes, fileName, originalMimeType, resolvedKind)
        val att = KnowledgeAttachment(
            id = UUID.randomUUID().toString(),
            recordId = recordId,
            projectId = projectId,
            fileName = fileName,
            kind = resolvedKind,
            originalMimeType = originalMimeType.ifBlank { opt.storedMimeType },
            mimeType = opt.storedMimeType,
            compressionCodec = opt.compressionCodec,
            originalBytes = opt.originalBytes,
            storedBytes = opt.storedBytes,
            sha256 = opt.sha256,
            width = opt.width,
            height = opt.height,
            caption = caption,
            extractedText = opt.extractedText,
            tags = tags,
            createdAt = System.currentTimeMillis()
        )
        attachments[att.id] = att
        return att to opt.deduplicated
    }

    override suspend fun readAttachmentBytes(attachment: KnowledgeAttachment): ByteArray? =
        blobStore.readDecompressedBytes(attachment.sha256, attachment.compressionCodec)

    override suspend fun deleteAttachment(id: String): Boolean {
        val existing = attachments.remove(id) ?: return false
        if (attachments.values.none { it.sha256 == existing.sha256 }) {
            blobStore.deleteBlob(existing.sha256)
        }
        return true
    }
}
