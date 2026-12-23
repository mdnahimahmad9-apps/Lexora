package com.lexora.knowledge.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class AssistantExchange(
    val question: String = "",
    val answer: String = "",
    val sourceLabel: String = "",
    val isListening: Boolean = false,
    val error: String? = null,
    val timestamp: Long = 0L
)

/** Shared last voice exchange so every screen can show it without binding to the service. */
object AssistantBus {
    private val _last = MutableStateFlow(AssistantExchange())
    val last: StateFlow<AssistantExchange> = _last

    fun setListening() {
        _last.value = _last.value.copy(isListening = true, error = null)
    }

    fun publish(question: String, answer: String, sourceLabel: String) {
        _last.value = AssistantExchange(
            question = question,
            answer = answer,
            sourceLabel = sourceLabel,
            isListening = false,
            timestamp = System.currentTimeMillis()
        )
    }

    fun publishError(message: String) {
        _last.value = _last.value.copy(isListening = false, error = message)
    }
}
