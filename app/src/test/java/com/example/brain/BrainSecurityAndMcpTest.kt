package com.example.brain

import com.example.brain.core.BrainStore
import com.example.brain.core.ImportResult
import com.example.brain.core.auth.AuthDecision
import com.example.brain.core.auth.AuthorizationEngine
import com.example.brain.core.auth.TokenCrypto
import com.example.brain.core.event.BrainEventBus
import com.example.brain.core.model.AccessLimits
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.AccessProtocol
import com.example.brain.core.model.AgentPersona
import com.example.brain.core.model.AgentRecord
import com.example.brain.core.model.ApprovalStatus
import com.example.brain.core.model.AuditLogEntry
import com.example.brain.core.model.AuditOutcome
import com.example.brain.core.model.ConflictRecord
import com.example.brain.core.model.ConflictStatus
import com.example.brain.core.model.CreatedProfileResult
import com.example.brain.core.model.DuplicateCandidate
import com.example.brain.core.model.EntityRelationship
import com.example.brain.core.model.EpistemicStatus
import com.example.brain.core.model.HybridSearchResult
import com.example.brain.core.model.KnowledgeRecord
import com.example.brain.core.model.KnowledgeType
import com.example.brain.core.model.NetworkMethod
import com.example.brain.core.model.PendingApproval
import com.example.brain.core.model.Permission
import com.example.brain.core.model.PermissionPreset
import com.example.brain.core.model.ProfileStatus
import com.example.brain.core.model.Project
import com.example.brain.core.model.ScopeRestriction
import com.example.brain.core.model.SessionCheckpoint
import com.example.brain.intelligence.HybridRetrievalEngine
import com.example.brain.intelligence.LocalNgramEmbeddingProvider
import com.example.brain.intelligence.MemoryIntelligenceEngine
import com.example.brain.protocol.McpJsonRpcHandler
import com.example.brain.protocol.McpStreamableHttpServer
import com.example.brain.protocol.QrCodeGenerator
import com.example.brain.protocol.RestApiHandler
import com.example.brain.storage.KnowledgeTransferCodec
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID
import java.util.concurrent.TimeUnit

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

    override suspend fun exportBackupJson(scope: ScopeRestriction?): String = "{}"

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
}
