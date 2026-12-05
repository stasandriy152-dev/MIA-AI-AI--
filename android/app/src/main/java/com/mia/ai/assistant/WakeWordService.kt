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
    private var speaker: org.vosk.SpeakerModel? = null
    private var print: Voiceprint.Print? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_WAKE) setAsleep(this, false)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!startInForeground()) { stopSelf(); return START_NOT_STICKY }
        if ((intent?.action == ACTION_REFRESH || intent?.action == ACTION_WAKE) && model != null) return START_STICKY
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
            .setContentText(getString(if (isAsleep(this)) R.string.wake_notification_asleep else R.string.wake_notification))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.wake_turn_off), stop)
            .apply {
                if (isAsleep(this@WakeWordService)) addAction(0, getString(R.string.wake_up_action), PendingIntent.getService(
                    this@WakeWordService, 5, Intent(this@WakeWordService, WakeWordService::class.java).setAction(ACTION_WAKE),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ))
            }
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
            // "Only my voice": compare the voice of each wake word with the owner's voiceprint.
            print = Voiceprint.load(this)
            if (print != null) speaker = runCatching { org.vosk.SpeakerModel(Voiceprint.spkDir(this).absolutePath) }
                .onFailure { Log.w(TAG, "speaker model: ${it.message}") }.getOrNull()
            if (speaker == null) print = null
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
            speaker?.let { rec.setSpeakerModel(it) }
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
        override fun onPartialResult(hypothesis: String?) = check(hypothesis, final = false)
        override fun onResult(hypothesis: String?) = check(hypothesis, final = true)
        override fun onFinalResult(hypothesis: String?) {}
        override fun onError(exception: Exception?) { Log.w(TAG, "recognizer: ${exception?.message}") }
        override fun onTimeout() {}
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingCall: Runnable? = null

    /**
     * "Соню, закрий" / "Софіє, назад" are done right here on the phone, instantly and without internet.
     * Only the name starts a voice call — after a short pause, in case a quick command follows it.
     */
    private fun check(json: String?, final: Boolean) {
        if (json == null || !isWakeWord(json)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTrigger < 4000) return
        print?.let { p ->
            // The voice is known only at the end of a phrase: wait for it, then check it is the owner.
            if (!final) return
            // Too short to tell the voice (no vector): let it through rather than ignore the owner.
            val v = Voiceprint.parseSpk(json)
            if (v != null) {
                val sim = Voiceprint.cosine(p.vector, v)
                Log.i(TAG, "voice similarity %.2f (needs %.2f)".format(sim, p.threshold))
                if (sim < p.threshold) return
            } else Log.i(TAG, "no voice vector, accepting")
        }
        val cmd = quickCommand(json)
        // Sleep mode: Sofia hears only "Соню, прокинься" (or "Соню, слухай").
        if (isAsleep(this)) {
            if (wakesUp(json)) { setAsleep(this, false); beep(android.media.ToneGenerator.TONE_PROP_BEEP2); lastTrigger = now }
            return
        }
        if (cmd == QuickCommand.SLEEP) {
            cancelPending()
            setAsleep(this, true)
            beep(android.media.ToneGenerator.TONE_PROP_NACK)
            lastTrigger = now
            return
        }
        if ((cmd == QuickCommand.HOME || cmd == QuickCommand.BACK) && runQuick(cmd)) {
            cancelPending()
            lastTrigger = now
            return
        }
        if (final) startCall()
        else if (pendingCall == null) pendingCall = Runnable { pendingCall = null; startCall() }.also { main.postDelayed(it, 1100) }
    }

    private fun cancelPending() {
        pendingCall?.let { main.removeCallbacks(it) }
        pendingCall = null
    }

    private fun startCall() {
        cancelPending()
        val now = SystemClock.elapsedRealtime()
        if (now - lastTrigger < 4000) return
        lastTrigger = now
        Log.i(TAG, "wake word heard")
        pauseListening()
        (application as MiaApp).container.live.start(autoEnd = true)
    }

    /** False when phone control is off: then Sofia answers by voice and explains how to turn it on. */
    private fun runQuick(cmd: QuickCommand): Boolean {
        val svc = com.mia.ai.phone.SofiaAccessibilityService.instance ?: return false
        val ok = svc.performGlobalAction(
            if (cmd == QuickCommand.BACK) android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
            else android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
        )
        Log.i(TAG, "quick command $cmd: $ok")
        if (ok) beep(android.media.ToneGenerator.TONE_PROP_ACK)
        return ok
    }

    private fun beep(tone: Int) = runCatching {
        val g = android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 60)
        g.startTone(tone, 200)
        main.postDelayed({ g.release() }, 500)
    }

    override fun onDestroy() {
        cancelPending()
        pauseListening()
        running = false
        runCatching { model?.close() }
        model = null
        runCatching { speaker?.close() }
        speaker = null
        scope.cancel()
        super.onDestroy()
    }

    /** What a quick command said after the name does. */
    enum class QuickCommand { HOME, BACK, SLEEP, WAKE }

    companion object {
        private const val TAG = "WakeWord"
        private const val CHANNEL = "sofia_wake_word"
        private const val NOTIFICATION_ID = 4712
        private const val ACTION_STOP = "com.mia.ai.STOP_WAKE_WORD"

        @Volatile var running = false
            private set

        /** Forms of her name that wake her: Софія / Софіє / Софійко, and the short Соня / Соню / Сонечко. */
        val WAKE_FORMS = listOf("софія", "софіє", "софію", "софійко", "софійка", "соня", "соню", "сонечко")

        /** Words for "close the app / go home" and "back" said right after her name. */
        private val HOME_WORDS = listOf("закрий", "закрити", "вийди", "вийти", "додому", "згорни", "зверни", "виходь", "головний", "головну")
        private val BACK_WORDS = listOf("назад")
        /** "Соню, спи / не слухай / помовч" → sleep mode; "Соню, прокинься / слухай" → back. */
        private val SLEEP_WORDS = listOf("спи", "засинай", "поспи", "відпочинь", "помовч", "замовкни", "мовчи", "відпочивай")
        private val WAKE_WORDS = listOf("прокинься", "прокидайся", "прокинся", "прокидайсь", "вставай", "слухай", "повернись")

        /**
         * In sleep mode: "Соню, прокинься" (any form of прокинутися), "Соню, слухай", or the name twice
         * ("Соню, Соню") — the last one works even if the offline model doesn't know the other words.
         */
        fun wakesUp(voskJson: String): Boolean {
            if (quickCommand(voskJson) == QuickCommand.WAKE) return true
            val words = voskJson.substringAfter(':', "").lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
            if (words.any { it.startsWith("прокин") || it.startsWith("прокид") }) return true
            return words.count { isWakeWord("{\"text\" : \"$it\"}") } >= 2
        }
        private const val ACTION_REFRESH = "com.mia.ai.REFRESH_WAKE_WORD"
        private const val ACTION_WAKE = "com.mia.ai.WAKE_UP"
        private const val PREFS = "wake_word"

        @Volatile private var asleepCache: Boolean? = null
        val asleep: Boolean get() = asleepCache ?: false

        fun isAsleep(context: Context): Boolean =
            asleepCache ?: context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("asleep", false).also { asleepCache = it }

        /** Sleep mode on/off; the notification shows it. */
        fun setAsleep(context: Context, value: Boolean) {
            asleepCache = value
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("asleep", value).apply()
            if (running) runCatching {
                ContextCompat.startForegroundService(context, Intent(context, WakeWordService::class.java).setAction(ACTION_REFRESH))
            }
        }

        /** "соню закрий" → HOME, "софіє назад" → BACK, anything else → null (a voice call). */
        fun quickCommand(voskJson: String): QuickCommand? {
            val words = voskJson.substringAfter(':', "").lowercase().split(Regex("[^\\p{L}]+"))
            val notListen = words.zipWithNext().any { (a, b) -> a == "не" && b in setOf("слухай", "слухати") }
            return when {
                notListen || words.any { it in SLEEP_WORDS } -> QuickCommand.SLEEP
                words.any { it in WAKE_WORDS } -> QuickCommand.WAKE
                words.any { it in HOME_WORDS } -> QuickCommand.HOME
                words.any { it in BACK_WORDS } -> QuickCommand.BACK
                else -> null
            }
        }

        /** Vosk grammar of the wake forms the model knows, or null when it has no word list (free mode). */
        fun buildGrammar(vocabulary: Set<String>?): String? {
            if (vocabulary == null) return null
            val known = WAKE_FORMS.filter { it in vocabulary }.distinct()
            if (known.isEmpty()) return null
            val commands = (HOME_WORDS + BACK_WORDS + SLEEP_WORDS + WAKE_WORDS + "не").filter { it in vocabulary }
            return (known + commands + "[unk]").joinToString(",", "[", "]") { "\"$it\"" }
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
