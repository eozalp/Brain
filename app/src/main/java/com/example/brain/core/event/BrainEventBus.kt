package com.example.brain.core.event

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

sealed class BrainEvent {
    abstract val timestamp: Long

    data class ToolInvoked(
        val agentName: String,
        val toolName: String,
        val allowed: Boolean,
        val projectId: String? = null,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BrainEvent()

    data class KnowledgeMutated(
        val actor: String,
        val projectId: String,
        val recordId: String,
        val title: String,
        val operation: String,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BrainEvent()

    data class ContinuityUpdated(
        val actor: String,
        val projectId: String,
        val kind: String, // "persona" or "handoff"
        val summary: String,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BrainEvent()

    data class SseClientChanged(
        val protocol: String, // "MCP" or "REST"
        val agentName: String,
        val connected: Boolean,
        val activeStreams: Int,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BrainEvent()

    data class SecurityAlert(
        val title: String,
        val detail: String,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BrainEvent()

    data class ServerStateChanged(
        val running: Boolean,
        val endpoint: String,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BrainEvent()

    /**
     * Enforces strict project-scope isolation for real-time SSE broadcasts so an agent restricted
     * to specific projects never receives event metadata from unauthorized workspaces.
     */
    fun isVisibleToScope(allowedProjects: Set<String>): Boolean {
        if (allowedProjects.isEmpty()) return true
        return when (this) {
            is KnowledgeMutated -> projectId in allowedProjects
            is ContinuityUpdated -> projectId in allowedProjects
            is ToolInvoked -> projectId == null || projectId in allowedProjects
            is SecurityAlert -> false // Security alerts are operator-only unless unrestricted
            is SseClientChanged -> false // Other clients' connections are never broadcast to scoped agents
            is ServerStateChanged -> true
        }
    }

    fun toPublicPayloadMap(): Map<String, Any?> = when (this) {
        is ToolInvoked -> mapOf(
            "type" to "tool_invoked",
            "agent" to agentName,
            "tool" to toolName,
            "allowed" to allowed,
            "project_id" to projectId,
            "timestamp" to timestamp
        )
        is KnowledgeMutated -> mapOf(
            "type" to "knowledge_mutated",
            "actor" to actor,
            "project_id" to projectId,
            "record_id" to recordId,
            "title" to title,
            "operation" to operation,
            "timestamp" to timestamp
        )
        is ContinuityUpdated -> mapOf(
            "type" to "continuity_updated",
            "actor" to actor,
            "project_id" to projectId,
            "kind" to kind,
            "summary" to summary,
            "timestamp" to timestamp
        )
        is SseClientChanged -> mapOf(
            "type" to "sse_client",
            "protocol" to protocol,
            "agent" to agentName,
            "connected" to connected,
            "active_streams" to activeStreams,
            "timestamp" to timestamp
        )
        is SecurityAlert -> mapOf(
            "type" to "security_alert",
            "title" to title,
            "detail" to detail,
            "timestamp" to timestamp
        )
        is ServerStateChanged -> mapOf(
            "type" to "server_state",
            "running" to running,
            "endpoint" to endpoint,
            "timestamp" to timestamp
        )
    }
}

class BrainEventBus {
    private val _events = MutableSharedFlow<BrainEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<BrainEvent> = _events.asSharedFlow()

    fun emit(event: BrainEvent) {
        _events.tryEmit(event)
    }
}
