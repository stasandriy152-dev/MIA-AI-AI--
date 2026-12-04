package com.mia.ai.ai

import com.mia.ai.data.settings.ApiMode
import com.mia.ai.data.settings.SettingsRepository

/** Resolves the current API connection from user settings (throws if not configured). */
suspend fun SettingsRepository.apiConnection(): ApiConnection {
    val s = current()
    if (!s.isConfigured) throw LlmException(ErrorKind.NOT_CONFIGURED, "API is not configured")
    val model = s.model.trim().ifEmpty { null }
    if (s.apiMode == ApiMode.DIRECT && model == null) throw LlmException(ErrorKind.NO_MODEL, "Model is required in direct mode")
    return ApiConnection(s.apiBase, accessToken(), model)
}
