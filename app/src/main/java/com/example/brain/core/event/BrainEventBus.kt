package com.example.brain.core.event

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

sealed class BrainEvent {
    data class ToolInvoked(
        val agentName: String,
        val toolName: String,
        val allowed: Boolean,
        val timestamp: Long = System.currentTimeMillis()
    ) : BrainEvent()

    data class SecurityAlert(
        val title: String,
        val detail: String,
        val timestamp: Long = System.currentTimeMillis()
    ) : BrainEvent()

    data class ServerStateChanged(
        val running: Boolean,
        val endpoint: String,
        val timestamp: Long = System.currentTimeMillis()
    ) : BrainEvent()
}

class BrainEventBus {
    private val _events = MutableSharedFlow<BrainEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<BrainEvent> = _events.asSharedFlow()

    fun emit(event: BrainEvent) {
        _events.tryEmit(event)
    }
}
