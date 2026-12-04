package com.mia.ai.ui.common

import com.mia.ai.ai.LlmClient
import com.mia.ai.data.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** Performs a real request to the AI endpoint to determine online / offline status. */
class StatusMonitor(private val llm: LlmClient, private val settings: SettingsRepository) {
    private val _status = MutableStateFlow(ConnectionStatus.CHECKING)
    val status: StateFlow<ConnectionStatus> = _status.asStateFlow()

    suspend fun refresh() {
        val s = settings.settings.first()
        if (!s.isConfigured) { _status.value = ConnectionStatus.NOT_CONFIGURED; return }
        _status.value = ConnectionStatus.CHECKING
        _status.value = try {
            llm.listModels(); ConnectionStatus.ONLINE
        } catch (e: Exception) {
            ConnectionStatus.OFFLINE
        }
    }

    fun markOnline() { _status.value = ConnectionStatus.ONLINE }
    fun markOffline() { _status.value = ConnectionStatus.OFFLINE }
}
