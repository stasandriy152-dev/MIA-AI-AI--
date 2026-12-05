package com.mia.ai.data.settings

enum class ApiMode { BACKEND, DIRECT }
enum class TtsEngine { ANDROID, CLOUD }

/** Voice chat engine: LIVE = real-time voice model (Gemini Live / OpenAI Realtime), CLASSIC = Android SpeechRecognizer + TTS. */
enum class VoiceEngine { LIVE, CLASSIC }

/** Which live voice service to ask the backend for. AUTO = Gemini if the server has a Gemini key. */
enum class LiveProvider { AUTO, GEMINI, OPENAI }
enum class ThemeChoice { PURPLE_NIGHT, PINK_NEON, MIDNIGHT, AMOLED }

data class AppSettings(
    // AI connection
    val apiMode: ApiMode = ApiMode.BACKEND,
    val baseUrl: String = "",
    val model: String = "",
    val temperature: Float = 0.9f,
    val hasAccessToken: Boolean = false,
    // About the user
    val userName: String = "",
    val language: String = "uk",
    // Personality (levels 0..2)
    val flirtLevel: Int = 1,
    val humorLevel: Int = 2,
    val jealousy: Boolean = true,
    val responseLength: Int = 1,
    val petName: String = "",
    val customPersona: String = "",
    // Voice
    val autoSpeak: Boolean = false,
    val ttsEngine: TtsEngine = TtsEngine.ANDROID,
    val androidVoice: String = "",
    val cloudVoice: String = "nova",
    val speechRate: Float = 1.0f,
    val speechPitch: Float = 1.1f,
    val voiceAutoSend: Boolean = true,
    // Live voice: Gemini Live (free) or OpenAI Realtime (paid), chosen by the backend's keys
    val voiceEngine: VoiceEngine = VoiceEngine.LIVE,
    val liveProvider: LiveProvider = LiveProvider.AUTO,
    val geminiVoice: String = "Sulafat",
    val liveVoice: String = "marin",
    val liveEconomy: Boolean = false,
    /** Listen for "Софіє" in the background (offline model, foreground service). */
    val wakeWord: Boolean = false,
    // Memory
    val autoMemory: Boolean = true,
    val autoSummaries: Boolean = true,
    // Initiative & notifications (times are minutes since midnight)
    val morningEnabled: Boolean = false,
    val morningMinutes: Int = 8 * 60 + 30,
    val nightEnabled: Boolean = false,
    val nightMinutes: Int = 22 * 60 + 30,
    val checkInEnabled: Boolean = false,
    val checkInHours: Int = 4,
    val quietStartMinutes: Int = 23 * 60,
    val quietEndMinutes: Int = 8 * 60,
    val remindersEnabled: Boolean = true,
    // Appearance
    val theme: ThemeChoice = ThemeChoice.PURPLE_NIGHT,
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && (apiMode == ApiMode.DIRECT || hasAccessToken)

    /** Base URL of the OpenAI-compatible API (always without trailing slash). */
    val apiBase: String
        get() {
            val trimmed = baseUrl.trim().trimEnd('/')
            return if (apiMode == ApiMode.BACKEND && !trimmed.endsWith("/v1")) "$trimmed/v1" else trimmed
        }

    fun isQuietTime(minutesOfDay: Int): Boolean =
        if (quietStartMinutes <= quietEndMinutes) minutesOfDay in quietStartMinutes until quietEndMinutes
        else minutesOfDay >= quietStartMinutes || minutesOfDay < quietEndMinutes
}
