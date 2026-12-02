package com.example.brain.protocol

import com.example.brain.core.event.BrainEvent
import com.example.brain.core.event.BrainEventBus
import com.example.brain.core.model.ServerRuntimeState
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight embedded dual-protocol host serving:
 * - MCP Streamable HTTP (2025-03-26) at /mcp
 * - REST API v1 with X-API-Key / Bearer authentication at /api/v1 endpoints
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
    private val mapAdapter = moshi.adapter<Map<String, Any>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    )
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val activeConnections = AtomicInteger(0)
    private val handledRequests = AtomicLong(0)

    @Volatile
    var mcpEnabled: Boolean = true

    @Volatile
    var restApiEnabled: Boolean = true

    private val _state = MutableStateFlow(ServerRuntimeState())
    val state: StateFlow<ServerRuntimeState> = _state.asStateFlow()

    companion object {
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 1024 * 1024 // 1 MB hard ceiling
    }

    fun configureProtocols(mcp: Boolean, rest: Boolean) {
        mcpEnabled = mcp
        restApiEnabled = rest
    }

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
                        body = """{"status":"ok","service":"brain","mcp_enabled":$mcpEnabled,"rest_api_enabled":${restApiEnabled && restApiHandler != null},"protocol":"${McpToolRegistry.MCP_PROTOCOL_VERSION}"}"""
                    )
                }

                path == "/mcp" && !mcpEnabled -> {
                    writeHttpResponse(output, 404, "Not Found", """{"error":"MCP Streamable HTTP protocol is disabled on this host"}""")
                }

                request.method == "POST" && path == "/mcp" -> {
                    val result = jsonRpcHandler.handleRequest(
                        rawBody = request.body,
                        bearerToken = bearerToken,
                        clientIp = clientIp
                    )
                    val sessionId = request.headers["mcp-session-id"] ?: UUID.randomUUID().toString()
                    val extraHeaders = mapOf(
                        "MCP-Protocol-Version" to McpToolRegistry.MCP_PROTOCOL_VERSION,
                        "Mcp-Session-Id" to sessionId
                    )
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

                request.method == "GET" && path == "/mcp" -> {
                    if (bearerToken.isNullOrBlank()) {
                        writeHttpResponse(
                            output,
                            401,
                            "Unauthorized",
                            """{"error":"Missing Bearer authentication token"}"""
                        )
                    } else {
                        writeHttpResponse(
                            output,
                            405,
                            "Method Not Allowed",
                            """{"error":"Use POST /mcp with JSON-RPC 2.0 Streamable HTTP"}"""
                        )
                    }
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
                        extraHeaders = mapOf("X-Brain-Guide" to "/api/v1/guide")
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
        output: java.io.OutputStream,
        status: Int,
        reason: String,
        body: String,
        contentType: String = "application/json; charset=utf-8",
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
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

