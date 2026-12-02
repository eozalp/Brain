package com.example.brain.protocol

import com.example.brain.core.auth.AuthDecision
import com.example.brain.core.event.BrainEvent
import com.example.brain.core.event.BrainEventBus
import com.example.brain.core.model.AccessProfile
import com.example.brain.core.model.ServerRuntimeState
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight embedded dual-protocol host serving:
 * - MCP Streamable HTTP (2025-03-26) at /mcp (POST JSON-RPC, GET authenticated SSE stream, DELETE session)
 * - REST API v1 with X-API-Key / Bearer authentication at /api/v1 endpoints (including GET /api/v1/events SSE)
 * - Public non-sensitive first-contact discovery hint at /
 *
 * Zero external daemon/Docker dependency, strict body size ceiling, zero wildcard CORS.
 */
class McpStreamableHttpServer(
    private val jsonRpcHandler: McpJsonRpcHandler,
    private val eventBus: BrainEventBus,
    private val restApiHandler: RestApiHandler? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    )
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val activeConnections = AtomicInteger(0)
    private val activeSseStreams = AtomicInteger(0)
    private val handledRequests = AtomicLong(0)
    private val activeMcpSessions = ConcurrentHashMap<String, String>() // sessionId -> profileId
    private val terminatedMcpSessions = ConcurrentHashMap.newKeySet<String>()
    private val openSseSockets = ConcurrentHashMap.newKeySet<Socket>()

    @Volatile
    var mcpEnabled: Boolean = true

    @Volatile
    var restApiEnabled: Boolean = true

    private val _state = MutableStateFlow(ServerRuntimeState())
    val state: StateFlow<ServerRuntimeState> = _state.asStateFlow()

    companion object {
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 6 * 1024 * 1024 // 6 MB hard ceiling (per-profile maxWriteBytes still enforced)
        private const val SSE_HEARTBEAT_MS = 15_000L
    }

    fun configureProtocols(mcp: Boolean, rest: Boolean) {
        mcpEnabled = mcp
        restApiEnabled = rest
    }

    fun currentSseStreamCount(): Int = activeSseStreams.get()

    @Synchronized
    fun start(bindHost: String = "0.0.0.0", port: Int = 8765): Int {
        if (_state.value.isRunning && serverSocket != null) {
            return serverSocket!!.localPort
        }
        return try {
            val addr = InetAddress.getByName(bindHost)
            val socket = ServerSocket(port, 32, addr)
            socket.reuseAddress = true
            serverSocket = socket
            val actualPort = socket.localPort

            _state.value = ServerRuntimeState(
                isRunning = true,
                boundAddress = bindHost,
                port = actualPort,
                startedAt = System.currentTimeMillis(),
                activeSessions = 0,
                totalHandledRequests = handledRequests.get(),
                lastError = null
            )
            eventBus.emit(BrainEvent.ServerStateChanged(true, "http://$bindHost:$actualPort/mcp"))

            acceptJob = scope.launch {
                while (isActive && !socket.isClosed) {
                    try {
                        val client = socket.accept()
                        launch { handleClient(client) }
                    } catch (_: SocketException) {
                        break
                    } catch (e: Exception) {
                        _state.update { it.copy(lastError = e.message) }
                    }
                }
            }
            actualPort
        } catch (e: Exception) {
            _state.update { it.copy(isRunning = false, lastError = e.message ?: "Failed to bind port $port") }
            throw e
        }
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        openSseSockets.forEach { runCatching { it.close() } }
        openSseSockets.clear()
        activeMcpSessions.clear()
        terminatedMcpSessions.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        _state.update {
            it.copy(
                isRunning = false,
                activeSessions = 0,
                startedAt = null
            )
        }
        eventBus.emit(BrainEvent.ServerStateChanged(false, ""))
    }

    private suspend fun handleClient(client: Socket) {
        val sessions = activeConnections.incrementAndGet()
        _state.update { it.copy(activeSessions = sessions) }
        try {
            client.soTimeout = 10_000
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()
            val clientIp = client.inetAddress?.hostAddress ?: "127.0.0.1"

            val request = readHttpRequest(input) ?: run {
                writeHttpResponse(output, 400, "Bad Request", """{"error":"Malformed HTTP request"}""")
                return
            }

            val total = handledRequests.incrementAndGet()
            _state.update { it.copy(totalHandledRequests = total) }

            val path = request.path.substringBefore("?")
            val authHeader = request.headers["authorization"]
            val bearerToken = authHeader
                ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
                ?.substring(7)
                ?.trim()
            val apiKey = request.headers["x-api-key"]?.trim()?.takeIf { it.isNotBlank() } ?: bearerToken

            when {
                // Non-sensitive first-contact root discovery hint (leaks zero vault data or tokens)
                request.method == "GET" && (path == "/" || path.isEmpty()) -> {
                    val discovery = mapAdapter.toJson(
                        AgentNavigationGuide.buildPublicRootDiscoveryMap(mcpEnabled, restApiEnabled && restApiHandler != null)
                    )
                    writeHttpResponse(
                        output = output,
                        status = 200,
                        reason = "OK",
                        body = discovery,
                        extraHeaders = mapOf("X-Brain-Guide" to "/api/v1/guide")
                    )
                }

                request.method == "GET" && path == "/health" -> {
                    writeHttpResponse(
                        output = output,
                        status = 200,
                        reason = "OK",
                        body = """{"status":"ok","service":"brain","mcp_enabled":$mcpEnabled,"rest_api_enabled":${restApiEnabled && restApiHandler != null},"sse_streams":${activeSseStreams.get()},"protocol":"${McpToolRegistry.MCP_PROTOCOL_VERSION}"}"""
                    )
                }

                path == "/mcp" && !mcpEnabled -> {
                    writeHttpResponse(output, 404, "Not Found", """{"error":"MCP Streamable HTTP protocol is disabled on this host"}""")
                }

                request.method == "POST" && path == "/mcp" -> {
                    val incomingSessionId = request.headers["mcp-session-id"]?.trim()?.takeIf { it.isNotBlank() }
                    val isInitializeBody = jsonRpcHandler.isInitializeRequest(request.body)

                    // MCP 2025-03-26 session validation: reject unknown or terminated Mcp-Session-Id with HTTP 404
                    if (incomingSessionId != null && !isInitializeBody) {
                        if (incomingSessionId in terminatedMcpSessions || !activeMcpSessions.containsKey(incomingSessionId)) {
                            writeHttpResponse(
                                output = output,
                                status = 404,
                                reason = "Not Found",
                                body = mapAdapter.toJson(
                                    mapOf(
                                        "jsonrpc" to "2.0",
                                        "id" to null,
                                        "error" to mapOf(
                                            "code" to -32004,
                                            "message" to "MCP session '$incomingSessionId' not found or terminated. Re-initialize via POST /mcp."
                                        )
                                    )
                                ),
                                extraHeaders = mapOf("MCP-Protocol-Version" to McpToolRegistry.MCP_PROTOCOL_VERSION)
                            )
                            return
                        }
                    }

                    val result = jsonRpcHandler.handleRequest(
                        rawBody = request.body,
                        bearerToken = bearerToken,
                        clientIp = clientIp
                    )

                    // Enforce session ownership if a session was provided by a different profile
                    if (incomingSessionId != null && !isInitializeBody && result.authenticatedProfileId != null) {
                        val owner = activeMcpSessions[incomingSessionId]
                        if (owner != null && owner != result.authenticatedProfileId) {
                            writeHttpResponse(
                                output = output,
                                status = 404,
                                reason = "Not Found",
                                body = mapAdapter.toJson(
                                    mapOf(
                                        "jsonrpc" to "2.0",
                                        "id" to null,
                                        "error" to mapOf(
                                            "code" to -32004,
                                            "message" to "MCP session '$incomingSessionId' not found."
                                        )
                                    )
                                ),
                                extraHeaders = mapOf("MCP-Protocol-Version" to McpToolRegistry.MCP_PROTOCOL_VERSION)
                            )
                            return
                        }
                    }

                    val responseSessionId = when {
                        result.isInitialize && result.httpStatus in 200..299 -> {
                            val minted = UUID.randomUUID().toString()
                            terminatedMcpSessions.remove(minted)
                            activeMcpSessions[minted] = result.authenticatedProfileId ?: clientIp
                            minted
                        }
                        incomingSessionId != null -> incomingSessionId
                        else -> null
                    }
                    val extraHeaders = buildMap {
                        put("MCP-Protocol-Version", McpToolRegistry.MCP_PROTOCOL_VERSION)
                        if (responseSessionId != null) put("Mcp-Session-Id", responseSessionId)
                    }
                    if (result.isNotificationAck) {
                        writeHttpResponse(output, 202, "Accepted", "", extraHeaders = extraHeaders)
                    } else {
                        writeHttpResponse(
                            output = output,
                            status = result.httpStatus,
                            reason = httpReason(result.httpStatus),
                            body = result.jsonResponse,
                            extraHeaders = extraHeaders
                        )
                    }
                }

                // MCP Streamable HTTP 2025-03-26: Authenticated real-time SSE stream
                request.method == "GET" && path == "/mcp" -> {
                    val auth = jsonRpcHandler.authenticateMcpTransport(bearerToken, clientIp, "mcp.sse.connect")
                    if (auth is AuthDecision.Denied) {
                        writeHttpResponse(
                            output = output,
                            status = auth.httpStatus,
                            reason = httpReason(auth.httpStatus),
                            body = mapAdapter.toJson(mapOf("error" to auth.reason))
                        )
                        return
                    }
                    val profile = (auth as AuthDecision.Allowed).profile
                    val incomingSessionId = request.headers["mcp-session-id"]?.trim()?.takeIf { it.isNotBlank() }
                    if (incomingSessionId != null && incomingSessionId in terminatedMcpSessions) {
                        writeHttpResponse(
                            output = output,
                            status = 404,
                            reason = "Not Found",
                            body = mapAdapter.toJson(mapOf("error" to "MCP session '$incomingSessionId' was terminated")),
                            extraHeaders = mapOf("MCP-Protocol-Version" to McpToolRegistry.MCP_PROTOCOL_VERSION)
                        )
                        return
                    }
                    val sessionId = incomingSessionId ?: UUID.randomUUID().toString()
                    activeMcpSessions[sessionId] = profile.id
                    streamSseEvents(
                        client = client,
                        output = output,
                        profile = profile,
                        protocol = "MCP",
                        extraHeaders = mapOf(
                            "MCP-Protocol-Version" to McpToolRegistry.MCP_PROTOCOL_VERSION,
                            "Mcp-Session-Id" to sessionId
                        ),
                        sessionId = sessionId
                    )
                }

                // MCP Streamable HTTP 2025-03-26: Authenticated session termination
                request.method == "DELETE" && path == "/mcp" -> {
                    val auth = jsonRpcHandler.authenticateMcpTransport(bearerToken, clientIp, "mcp.session.delete")
                    if (auth is AuthDecision.Denied) {
                        writeHttpResponse(
                            output = output,
                            status = auth.httpStatus,
                            reason = httpReason(auth.httpStatus),
                            body = mapAdapter.toJson(mapOf("error" to auth.reason))
                        )
                        return
                    }
                    val profile = (auth as AuthDecision.Allowed).profile
                    val sessionId = request.headers["mcp-session-id"]?.trim().orEmpty()
                    val owner = if (sessionId.isNotBlank()) activeMcpSessions[sessionId] else null
                    if (sessionId.isBlank() || owner == null || (owner != profile.id && owner != clientIp)) {
                        writeHttpResponse(
                            output = output,
                            status = 404,
                            reason = "Not Found",
                            body = mapAdapter.toJson(mapOf("error" to "MCP session not found or already terminated", "session_id" to sessionId)),
                            extraHeaders = mapOf("MCP-Protocol-Version" to McpToolRegistry.MCP_PROTOCOL_VERSION)
                        )
                        return
                    }
                    activeMcpSessions.remove(sessionId)
                    terminatedMcpSessions.add(sessionId)
                    writeHttpResponse(
                        output = output,
                        status = 200,
                        reason = "OK",
                        body = mapAdapter.toJson(mapOf("terminated" to true, "session_id" to sessionId)),
                        extraHeaders = mapOf("MCP-Protocol-Version" to McpToolRegistry.MCP_PROTOCOL_VERSION)
                    )
                }

                // REST API v1: Authenticated real-time SSE stream
                request.method == "GET" && path == "/api/v1/events" -> {
                    if (!restApiEnabled || restApiHandler == null) {
                        writeHttpResponse(output, 404, "Not Found", """{"error":"REST API is disabled on this host"}""")
                        return
                    }
                    val auth = restApiHandler.authenticateRestStream(apiKey, clientIp)
                    if (auth is AuthDecision.Denied) {
                        writeHttpResponse(
                            output = output,
                            status = auth.httpStatus,
                            reason = httpReason(auth.httpStatus),
                            body = mapAdapter.toJson(mapOf("error" to auth.reason)),
                            extraHeaders = mapOf("X-Brain-Guide" to "/api/v1/guide")
                        )
                        return
                    }
                    val profile = (auth as AuthDecision.Allowed).profile
                    streamSseEvents(
                        client = client,
                        output = output,
                        profile = profile,
                        protocol = "REST",
                        extraHeaders = mapOf("X-Brain-Guide" to "/api/v1/guide"),
                        sessionId = UUID.randomUUID().toString()
                    )
                }

                path == "/api/v1" || path.startsWith("/api/v1/") -> {
                    if (!restApiEnabled || restApiHandler == null) {
                        writeHttpResponse(output, 404, "Not Found", """{"error":"REST API is disabled on this host"}""")
                        return
                    }
                    val result = restApiHandler.handleRequest(
                        method = request.method,
                        rawPath = request.path,
                        body = request.body,
                        apiKey = apiKey,
                        clientIp = clientIp
                    )
                    writeHttpResponse(
                        output = output,
                        status = result.httpStatus,
                        reason = httpReason(result.httpStatus),
                        body = result.body,
                        contentType = result.contentType,
                        extraHeaders = mapOf("X-Brain-Guide" to "/api/v1/guide"),
                        rawBodyBytes = result.rawBytes
                    )
                }

                else -> {
                    writeHttpResponse(
                        output,
                        404,
                        "Not Found",
                        """{"error":"Route not found","hint":"Send GET / for discovery, GET /api/v1/guide (with X-API-Key) for REST, or POST /mcp for MCP"}"""
                    )
                }
            }
        } catch (e: PayloadTooLargeException) {
            runCatching {
                writeHttpResponse(
                    client.getOutputStream(),
                    413,
                    "Payload Too Large",
                    """{"error":"${e.message}"}"""
                )
            }
        } catch (_: Exception) {
            runCatching {
                writeHttpResponse(
                    client.getOutputStream(),
                    500,
                    "Internal Server Error",
                    """{"error":"Server processing error"}"""
                )
            }
        } finally {
            runCatching { client.close() }
            val remaining = activeConnections.decrementAndGet().coerceAtLeast(0)
            _state.update { it.copy(activeSessions = remaining) }
        }
    }

    /**
     * Streams authenticated, scope-filtered Server-Sent Events (SSE) to an MCP or REST subscriber.
     * Strictly enforces allowedProjects scope so cross-project mutations are never leaked.
     */
    private suspend fun streamSseEvents(
        client: Socket,
        output: OutputStream,
        profile: AccessProfile,
        protocol: String,
        extraHeaders: Map<String, String>,
        sessionId: String
    ) {
        client.soTimeout = 0
        openSseSockets.add(client)
        val count = activeSseStreams.incrementAndGet()
        eventBus.emit(BrainEvent.SseClientChanged(protocol, profile.agentName, connected = true, activeStreams = count))

        val writeLock = Any()
        var heartbeatJob: Job? = null
        try {
            val headerSb = StringBuilder()
            headerSb.append("HTTP/1.1 200 OK\r\n")
            headerSb.append("Content-Type: text/event-stream; charset=utf-8\r\n")
            headerSb.append("Cache-Control: no-cache, no-store\r\n")
            headerSb.append("X-Content-Type-Options: nosniff\r\n")
            headerSb.append("Connection: keep-alive\r\n")
            for ((k, v) in extraHeaders) {
                headerSb.append(k).append(": ").append(v).append("\r\n")
            }
            headerSb.append("\r\n")
            synchronized(writeLock) {
                output.write(headerSb.toString().toByteArray(Charsets.UTF_8))
                val readyData = mapAdapter.toJson(
                    mapOf(
                        "status" to "connected",
                        "protocol" to protocol,
                        "session_id" to sessionId,
                        "agent" to profile.agentName,
                        "scope" to profile.scope.summary()
                    )
                )
                output.write("event: ready\ndata: $readyData\n\n".toByteArray(Charsets.UTF_8))
                output.flush()
            }

            heartbeatJob = scope.launch {
                while (isActive && !client.isClosed) {
                    delay(SSE_HEARTBEAT_MS)
                    try {
                        synchronized(writeLock) {
                            output.write(": keep-alive\n\n".toByteArray(Charsets.UTF_8))
                            output.flush()
                        }
                    } catch (_: Exception) {
                        runCatching { client.close() }
                        break
                    }
                }
            }

            eventBus.events.collect { event ->
                if (client.isClosed) throw SocketException("SSE client closed")
                if (!event.isVisibleToScope(profile.scope.allowedProjects)) return@collect
                val frame = if (protocol == "MCP") {
                    val notification = mapAdapter.toJson(
                        mapOf(
                            "jsonrpc" to "2.0",
                            "method" to "notifications/brain/event",
                            "params" to event.toPublicPayloadMap()
                        )
                    )
                    "event: message\ndata: $notification\n\n"
                } else {
                    val payload = mapAdapter.toJson(event.toPublicPayloadMap())
                    "event: brain_event\ndata: $payload\n\n"
                }
                synchronized(writeLock) {
                    output.write(frame.toByteArray(Charsets.UTF_8))
                    output.flush()
                }
            }
        } catch (_: Exception) {
            // Normal client disconnect or server shutdown
        } finally {
            heartbeatJob?.cancel()
            openSseSockets.remove(client)
            val remaining = activeSseStreams.decrementAndGet().coerceAtLeast(0)
            eventBus.emit(BrainEvent.SseClientChanged(protocol, profile.agentName, connected = false, activeStreams = remaining))
        }
    }

    private data class RawHttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String
    )

    private class PayloadTooLargeException(message: String) : Exception(message)

    private fun readHttpRequest(input: BufferedInputStream): RawHttpRequest? {
        val headerBuffer = ByteArrayOutputStream()
        var matched = 0
        while (headerBuffer.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) break
            headerBuffer.write(b)
            matched = when {
                b == '\r'.code && (matched == 0 || matched == 2) -> matched + 1
                b == '\n'.code && (matched == 1 || matched == 3) -> matched + 1
                else -> 0
            }
            if (matched == 4) break
        }
        if (headerBuffer.size() == 0) return null

        val headerText = headerBuffer.toString(Charsets.UTF_8.name())
        val lines = headerText.split("\r\n").filter { it.isNotEmpty() }
        val requestLine = lines.firstOrNull()?.split(" ") ?: return null
        if (requestLine.size < 2) return null

        val method = requestLine[0].uppercase()
        val path = requestLine[1]
        val headers = mutableMapOf<String, String>()
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }

        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
            throw PayloadTooLargeException("Request exceeds hard body cap of $MAX_BODY_BYTES bytes")
        }

        val bodyBytes = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val read = input.read(bodyBytes, offset, contentLength - offset)
            if (read == -1) break
            offset += read
        }

        return RawHttpRequest(
            method = method,
            path = path,
            headers = headers,
            body = String(bodyBytes, 0, offset, Charsets.UTF_8)
        )
    }

    private fun writeHttpResponse(
        output: OutputStream,
        status: Int,
        reason: String,
        body: String,
        contentType: String = "application/json; charset=utf-8",
        extraHeaders: Map<String, String> = emptyMap(),
        rawBodyBytes: ByteArray? = null
    ) {
        val bodyBytes = rawBodyBytes ?: body.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(bodyBytes.size).append("\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        sb.append("Connection: close\r\n")
        for ((k, v) in extraHeaders) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(Charsets.UTF_8))
        if (bodyBytes.isNotEmpty()) {
            output.write(bodyBytes)
        }
        output.flush()
    }

    private fun httpReason(status: Int): String = when (status) {
        200 -> "OK"
        201 -> "Created"
        202 -> "Accepted"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        413 -> "Payload Too Large"
        429 -> "Too Many Requests"
        else -> "Internal Server Error"
    }
}
