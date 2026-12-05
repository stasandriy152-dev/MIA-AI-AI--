package com.mia.ai.assistant

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mia.ai.MainActivity
import com.mia.ai.MiaApp
import com.mia.ai.R
import com.mia.ai.phone.AppMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService

/**
 * "Софіє" — Sofia answers any time, like a home assistant.
 *
 * While turned on (by the user, in settings) this foreground service listens with an OFFLINE speech model:
 * no audio leaves the phone until the wake word is heard. Then it starts a live voice call that ends by
 * itself after ~40 s of silence or when the user says goodbye, and goes back to waiting for the wake word.
 * Android shows a permanent notification while it runs. It uses some battery.
 */
class WakeWordService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var model: Model? = null
    private var speech: SpeechService? = null
    private var watcher: Job? = null
    private var lastTrigger = 0L
    private var grammar: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!startInForeground()) { stopSelf(); return START_NOT_STICKY }
        running = true
        if (model == null) scope.launch { loadAndListen() }
        if (watcher == null) watcher = scope.launch { watchCalls() }
        return START_STICKY
    }

    private fun startInForeground(): Boolean {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.wake_channel), NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(
            this, 3, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 4, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.mia_name))
            .setContentText(getString(R.string.wake_notification))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.wake_turn_off), stop)
            .build()
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTIFICATION_ID, n)
        }.onFailure { Log.w(TAG, "can't start in foreground: ${it.message}") }.isSuccess
    }

    private fun loadAndListen() {
        try {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            if (!WakeModel.isReady(this)) { Log.w(TAG, "model not downloaded"); stopSelf(); return }
            model = Model(WakeModel.dir(this).absolutePath)
            grammar = buildGrammar(WakeModel.vocabulary(this))
            Log.i(TAG, "listening with ${if (grammar != null) "grammar $grammar" else "free speech"}")
            listen()
        } catch (e: Throwable) {
            Log.w(TAG, "wake word failed: ${e.message}")
            stopSelf()
        }
    }

    @Synchronized
    private fun listen() {
        val m = model ?: return
        if (speech != null) return
        if ((application as MiaApp).container.live.state.value.inCall) return
        try {
            // Listening only for Sofia's name (plus "[unk]" for everything else) is far more reliable than
            // free speech recognition with the tiny offline model; without a vocabulary list, free mode.
            val rec = grammar?.let { g -> runCatching { Recognizer(m, 16000f, g) }.getOrNull() } ?: Recognizer(m, 16000f)
            speech = SpeechService(rec, 16000f).also { it.startListening(listener) }
        } catch (e: Throwable) {
            Log.w(TAG, "can't listen: ${e.message}")
        }
    }

    @Synchronized
    private fun pauseListening() {
        speech?.let { runCatching { it.stop(); it.shutdown() } }
        speech = null
    }

    /** Free the microphone during a call; listen again when it ends. */
    private suspend fun watchCalls() {
        (application as MiaApp).container.live.state.collect { st ->
            if (st.inCall) pauseListening() else if (model != null) listen()
        }
    }

    private val listener = object : RecognitionListener {
        override fun onPartialResult(hypothesis: String?) = check(hypothesis)
        override fun onResult(hypothesis: String?) = check(hypothesis)
        override fun onFinalResult(hypothesis: String?) {}
        override fun onError(exception: Exception?) { Log.w(TAG, "recognizer: ${exception?.message}") }
        override fun onTimeout() {}
    }

    private fun check(json: String?) {
        if (json == null || !isWakeWord(json)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTrigger < 4000) return
        lastTrigger = now
        Log.i(TAG, "wake word heard")
        pauseListening()
        (application as MiaApp).container.live.start(autoEnd = true)
    }

    override fun onDestroy() {
        running = false
        pauseListening()
        runCatching { model?.close() }
        model = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WakeWord"
        private const val CHANNEL = "sofia_wake_word"
        private const val NOTIFICATION_ID = 4712
        private const val ACTION_STOP = "com.mia.ai.STOP_WAKE_WORD"

        @Volatile var running = false
            private set

        /** Forms of her name that wake her: Софія / Софіє / Софійко, and the short Соня / Соню / Сонечко. */
        val WAKE_FORMS = listOf("софія", "софіє", "софію", "софійко", "софійка", "соня", "соню", "сонечко")

        /** Vosk grammar of the wake forms the model knows, or null when it has no word list (free mode). */
        fun buildGrammar(vocabulary: Set<String>?): String? {
            if (vocabulary == null) return null
            val known = WAKE_FORMS.filter { it in vocabulary }.distinct()
            if (known.isEmpty()) return null
            return (known + "[unk]").joinToString(",", "[", "]") { "\"$it\"" }
        }

        /** Sofia's name in a Vosk result like {"partial" : "привіт софіє"}. */
        fun isWakeWord(voskJson: String): Boolean {
            val text = voskJson.substringAfter(':', "").lowercase()
            return text.split(Regex("[^\\p{L}]+")).any { w ->
                val n = AppMatcher.normalize(w)
                // "софія", "софіє", "софійко" — but not "софі"/"софа"/"софу" (a sofa).
                (n.startsWith("софі") && n.length in 5..8) ||
                    // "соня", "соню", "сонечко" — but not "сон"/"сонце"/"сонний".
                    n == "соня" || n == "соню" || n == "сонечко"
            }
        }

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, WakeWordService::class.java)) }
        }

        /** Asks once to let the wake word keep listening when the phone saves battery (Android would stop it). */
        fun askBatteryExemption(context: Context) {
            val pm = context.getSystemService(android.os.PowerManager::class.java) ?: return
            if (pm.isIgnoringBatteryOptimizations(context.packageName)) return
            runCatching {
                context.startActivity(
                    Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + context.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, WakeWordService::class.java)) }
        }
    }
}
