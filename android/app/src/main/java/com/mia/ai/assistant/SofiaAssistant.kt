package com.mia.ai.assistant

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import com.mia.ai.MainActivity

/**
 * Lets the user pick Sofia as the phone's "Digital assistant app" (Settings → Apps → Default apps).
 * Then a long press on Home (or the side key, if set so) opens Sofia and starts a voice conversation.
 */
class SofiaVoiceInteractionService : VoiceInteractionService() {
    /** Android starts this when Sofia is the phone's assistant (also after a restart): start listening for her name. */
    override fun onReady() {
        super.onReady()
        WakeWordService.startIfEnabled(this)
    }
}

class SofiaVoiceSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = SofiaVoiceSession(this)
}

class SofiaVoiceSession(context: android.content.Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_START_LIVE, true)
        runCatching { startAssistantActivity(intent) }.onFailure { runCatching { context.startActivity(intent) } }
        finish()
    }
}

/** Required by Android for an assistant app; Sofia's own voice recognition runs inside the live call. */
class SofiaRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        runCatching { listener?.error(SpeechRecognizer.ERROR_CLIENT) }
    }
    override fun onCancel(listener: Callback?) {}
    override fun onStopListening(listener: Callback?) {}
}
