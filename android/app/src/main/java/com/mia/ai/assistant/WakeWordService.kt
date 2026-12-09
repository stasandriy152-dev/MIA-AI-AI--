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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer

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
    private var speech: WakeMic? = null
    private var watcher: Job? = null
    private var lastTrigger = 0L
    private var grammar: String? = null
    private var speaker: org.vosk.SpeakerModel? = null
    private var print: Voiceprint.Print? = null
    private var recognizer: Recognizer? = null
    @Volatile private var loading = false
    private var keepWarm: Job? = null
    private var guard: Job? = null
    /** Started while no Sofia screen was visible: Android may hand us a muted microphone, so we check it. */
    private var startedInBackground = false
    /** The current call was started by the wake word (not by a button on the screen). */
    @Volatile private var wakeCall = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_WAKE) setAsleep(this, false)
        if (intent?.action == ACTION_STOP && !startPending) {
            stopSelf()
            return START_NOT_STICKY
        }
        val shown = startInForeground()
        startPending = false
        if (shown && (stopRequested || intent?.action == ACTION_STOP)) {
            // Turned off right after it was turned on: stop now that Android saw the notification.
            stopRequested = false
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }
        if (!shown) {
            // Android refuses a microphone service started from the background (e.g. after the phone closed
            // Sofia to save memory). Ask the user for one tap instead of silently going deaf.
            postResumeNotice()
            stopSelf()
            return START_NOT_STICKY
        }
        if ((intent?.action == ACTION_REFRESH || intent?.action == ACTION_WAKE) && (model != null || loading)) return START_STICKY
        running = true
        getSystemService(NotificationManager::class.java).cancel(ALERT_ID)
        if (model == null && !loading) {
            // A tap on our notification counts as the user starting it, so the microphone works then.
            startedInBackground = !appVisible() && intent?.action != ACTION_RESUME
            loading = true
            scope.launch { loadAndListen() }
        }
        if (watcher == null) watcher = scope.launch { watchCalls() }
        if (keepWarm == null) keepWarm = scope.launch { keepServerAwake() }
        if (guard == null) guard = scope.launch { watchdog() }
        return START_STICKY
    }

    private fun appVisible() = runCatching {
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    }.getOrDefault(false)

    private fun postResumeNotice() = postResumeNotice(this)
    private fun notifyAlert(text: String) = notifyAlert(this, text)

    /**
     * After a muted start Android records only silence: Sofia would look on but never hear her name.
     * Detect that and ask for a tap instead.
     */
    private fun checkMicNotMuted() {
        if (!startedInBackground || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        main.postDelayed({
            if (speech == null) return@postDelayed
            val am = getSystemService(android.media.AudioManager::class.java)
            val muted = runCatching { am.activeRecordingConfigurations.any { it.isClientSilenced } }.getOrDefault(false)
            if (muted) {
                Log.w(TAG, "microphone is muted for a background start")
                postResumeNotice()
                stopSelf()
            } else startedInBackground = false
        }, 3000)
    }

    /**
     * The free server falls asleep after 15 minutes without requests and then needs up to a minute to
     * wake up: that minute of silence after "Соню" looks like Sofia ignoring the user. While the wake word
     * is on, a tiny request every 13 minutes keeps it awake.
     */
    private suspend fun keepServerAwake() {
        while (true) {
            warmUpServer()
            kotlinx.coroutines.delay(13 * 60_000L)
        }
    }

    private var lastWarmUp = 0L

    private fun warmUpServer() {
        val now = SystemClock.elapsedRealtime()
        if (lastWarmUp != 0L && now - lastWarmUp < 60_000) return
        lastWarmUp = now
        scope.launch {
            runCatching {
                val c = (application as MiaApp).container
                val s = c.settings.current()
                if (s.apiMode != com.mia.ai.data.settings.ApiMode.BACKEND || s.baseUrl.isBlank()) return@runCatching
                val url = s.baseUrl.trim().trimEnd('/').removeSuffix("/v1") + "/health"
                c.httpClient.newCall(okhttp3.Request.Builder().url(url).build()).execute().close()
            }.onFailure { Log.i(TAG, "warm-up: ${it.message}") }
        }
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
            val m = Model(WakeModel.dir(this).absolutePath)
            grammar = buildGrammar(WakeModel.vocabulary(this))
            // "Only my voice": compare the voice of each wake word with the owner's voiceprint.
            print = Voiceprint.load(this)
            if (print != null) speaker = runCatching { org.vosk.SpeakerModel(Voiceprint.spkDir(this).absolutePath) }
                .onFailure { Log.w(TAG, "speaker model: ${it.message}") }.getOrNull()
            if (speaker == null) print = null
            // Set last: the call watcher starts listening as soon as it sees a model.
            model = m
            Log.i(TAG, "listening with ${if (grammar != null) "grammar $grammar" else "free speech"}")
            listen()
            checkMicNotMuted()
        } catch (e: Throwable) {
            Log.w(TAG, "wake word failed: ${e.message}")
            stopSelf()
        } finally {
            loading = false
        }
    }

    @Synchronized
    private fun listen() {
        val m = model ?: return
        speech?.let { if (it.alive || it.capturing) return else pauseListening() }
        if ((application as MiaApp).container.live.state.value.inCall) return
        try {
            // Listening only for Sofia's name (plus "[unk]" for everything else) is far more reliable than
            // free speech recognition with the tiny offline model; without a vocabulary list, free mode.
            val rec = grammar?.let { g -> runCatching { Recognizer(m, 16000f, g) }.getOrNull() } ?: Recognizer(m, 16000f)
            speaker?.let { rec.setSpeakerModel(it) }
            recognizer = rec
            speech = WakeMic(
                rec,
                onPartial = { h -> main.post { check(h, final = false) } },
                onResult = { h -> main.post { check(h, final = true) } },
                onError = { e -> Log.w(TAG, "microphone: $e"); main.postDelayed({ restartListening() }, 1500) },
            ).also { it.start() }
        } catch (e: Throwable) {
            Log.w(TAG, "can't listen: ${e.message}")
        }
    }

    /** The microphone loop died (e.g. right after a call): start a fresh one, unless a call is on. */
    private fun restartListening() {
        if (!running || model == null) return
        if ((application as MiaApp).container.live.state.value.inCall) return
        val mic = speech
        if (mic != null && mic.alive) return
        Log.i(TAG, "restarting the microphone")
        pauseListening()
        listen()
    }

    /**
     * Safety net: every 15 s check that Sofia is really listening when no call is on. Without it one lost
     * microphone (after opening an app, a call, another app recording) left her deaf until the app was opened.
     */
    private suspend fun watchdog() {
        while (true) {
            kotlinx.coroutines.delay(15_000)
            withMain { restartListening() }
        }
    }

    private suspend fun withMain(block: () -> Unit) =
        kotlinx.coroutines.withContext(Dispatchers.Main) { block() }

    @Synchronized
    private fun pauseListening() {
        speech?.shutdown()
        speech = null
        // shutdown() has joined the microphone thread, so the recognizer is free to close (native memory).
        recognizer?.let { runCatching { it.close() } }
        recognizer = null
    }

    /**
     * The call takes over the microphone: stop listening and hand over what the user said since just
     * before the name (e.g. «Соню, вийди з телеграму»), so the request isn't lost while connecting.
     */
    @Synchronized
    private fun takeCallAudio(): ByteArray? {
        val mic = speech ?: return null
        speech = null
        val audio = mic.finish()
        recognizer?.let { runCatching { it.close() } }
        recognizer = null
        Log.i(TAG, "handing ${(audio?.size ?: 0) / 32} ms of speech to the call")
        return audio
    }

    /** Free the microphone during a call; listen again when it ends. */
    private suspend fun watchCalls() {
        var prev: com.mia.ai.voice.live.LiveStatus? = null
        (application as MiaApp).container.live.state.collect { st ->
            // A call started by the wake word keeps the microphone until it takes the recorded speech.
            if (st.inCall) { if (speech?.capturing != true) pauseListening() }
            else {
                speech?.capturing = false
                if (model != null) listen()
            }
            if (st.status == com.mia.ai.voice.live.LiveStatus.FAILED && prev != st.status && wakeCall) {
                wakeCall = false
                callFailed(st.error)
            }
            if (st.status == com.mia.ai.voice.live.LiveStatus.IDLE) wakeCall = false
            prev = st.status
        }
    }

    /**
     * A call started by "Соню" could not connect. On the home screen nobody sees the error on Sofia's
     * screen, so she tells it with a low tone and a notification instead of just staying silent.
     */
    private fun callFailed(error: com.mia.ai.voice.live.LiveError?) {
        Log.w(TAG, "wake call failed: ${error?.kind} ${error?.detail}")
        beep(android.media.ToneGenerator.TONE_SUP_ERROR)
        if (appVisible()) return
        val text = getString(when (error?.kind) {
            com.mia.ai.voice.live.LiveErrorKind.NOT_CONFIGURED, com.mia.ai.voice.live.LiveErrorKind.DIRECT_MODE,
            com.mia.ai.voice.live.LiveErrorKind.AUTH, com.mia.ai.voice.live.LiveErrorKind.OLD_SERVER -> R.string.wake_call_failed_setup
            com.mia.ai.voice.live.LiveErrorKind.RATE_LIMIT -> R.string.wake_call_failed_limit
            com.mia.ai.voice.live.LiveErrorKind.MIC -> R.string.wake_call_failed_mic
            else -> R.string.wake_call_failed_network
        })
        notifyAlert(text)
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingCall: Runnable? = null

    /**
     * "Соню, закрий" / "Софіє, назад" are done right here on the phone, instantly and without internet.
     * Only the name starts a voice call — after a short pause, in case a quick command follows it.
     */
    private fun check(json: String?, final: Boolean) {
        if (json == null) return
        if (!isWakeWord(json)) {
            if (final) report(json, Heard.Outcome.NO_NAME)
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastTrigger < 4000) return
        // Her name was (probably) said: wake the server now, while the voice is still being checked.
        if (!isAsleep(this)) warmUpServer()
        // A phone action ("Соню, закрий", "Соню, бери") counts only when the command comes right after her name
        // in the whole, finished phrase: the offline model squeezes any speech or noise into its few words, and
        // a stray "екран"/"стіл" in the middle of a sentence used to throw the user to the home screen.
        val raw = quickCommand(json)
        val action = raw == QuickCommand.HOME || raw == QuickCommand.BACK || raw == QuickCommand.ACCEPT || raw == QuickCommand.DELIVERED ||
            raw in MUSIC_COMMANDS
        if (action && !final) return
        val cmd = if (action && !commandRightAfterName(json)) null else raw
        // While a video or music plays (e.g. in the app Sofia just opened) its sound spoils the voice
        // vector and the owner gets ignored: then the name alone is enough.
        val mediaPlaying = runCatching { getSystemService(android.media.AudioManager::class.java).isMusicActive }.getOrDefault(false)
        if (!mediaPlaying) print?.let { p ->
            // The voice is known only at the end of a phrase: wait for it, then check it is the owner.
            if (!final) return
            // Too short to tell the voice (no vector): let it through rather than ignore the owner.
            val v = Voiceprint.parseSpk(json)
            if (v != null) {
                val sim = Voiceprint.cosine(p.vector, v)
                Log.i(TAG, "voice similarity %.2f (needs %.2f)".format(sim, p.threshold))
                if (sim < p.threshold) { report(json, Heard.Outcome.OTHER_VOICE, sim, p.threshold); return }
                report(json, Heard.Outcome.HEARD, sim, p.threshold)
            } else Log.i(TAG, "no voice vector, accepting")
        }
        // Sleep mode: Sofia hears only "Соню, прокинься" (or "Соню, слухай").
        if (final && print == null) report(json, if (isAsleep(this)) Heard.Outcome.ASLEEP else Heard.Outcome.HEARD)
        if (isAsleep(this)) {
            if (print != null) report(json, Heard.Outcome.ASLEEP)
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
        if (cmd == QuickCommand.ACCEPT || cmd == QuickCommand.DELIVERED) {
            cancelPending()
            lastTrigger = now
            runCourier(cmd)
            return
        }
        if (cmd != null && cmd in MUSIC_COMMANDS) {
            cancelPending()
            lastTrigger = now
            runMusic(cmd)
            return
        }
        if ((cmd == QuickCommand.HOME || cmd == QuickCommand.BACK) && runQuick(cmd)) {
            cancelPending()
            lastTrigger = now
            return
        }
        if (final) startCall(lookbackMs = 5000)
        else if (pendingCall == null) pendingCall = Runnable { pendingCall = null; startCall(lookbackMs = 3500) }.also { main.postDelayed(it, 1100) }
    }

    private fun cancelPending() {
        pendingCall?.let { main.removeCallbacks(it) }
        pendingCall = null
    }

    private fun report(json: String, outcome: Heard.Outcome, similarity: Float? = null, threshold: Float? = null) {
        val text = Regex("\"(?:text|partial)\"\\s*:\\s*\"([^\"]*)\"").find(json)?.groupValues?.get(1)?.trim().orEmpty()
        if (text.isEmpty()) return
        heard.value = Heard(text, outcome, similarity, threshold)
    }

    private fun startCall(lookbackMs: Long) {
        cancelPending()
        val now = SystemClock.elapsedRealtime()
        if (now - lastTrigger < 4000) return
        lastTrigger = now
        Log.i(TAG, "wake word heard")
        // Keep recording while the call connects; the call takes this audio and the microphone.
        val mic = speech
        if (mic != null) mic.startCapture(lookbackMs) else pauseListening()
        // A short tone right away, so the user knows she heard even if connecting takes a few seconds.
        beep(android.media.ToneGenerator.TONE_PROP_BEEP)
        wakeCall = true
        (application as MiaApp).container.live.start(autoEnd = true, preRoll = if (mic != null) ({ takeCallAudio() }) else null, byWakeWord = true)
    }

    /**
     * Goes home / back through phone control, trying twice (some phones ignore the first request).
     * Without phone control it still tries to show the home screen and tells the user, with a low tone
     * and a notification, that phone control needs turning on; a voice call wouldn't help then.
     */
    private fun runQuick(cmd: QuickCommand): Boolean {
        val action = if (cmd == QuickCommand.BACK) android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
        else android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
        val svc = com.mia.ai.phone.SofiaAccessibilityService.instance
        if (svc == null) {
            Log.w(TAG, "quick command $cmd: phone control is off")
            if (cmd == QuickCommand.HOME) com.mia.ai.phone.SofiaAccessibilityService.homeWithoutService(this)
            beep(android.media.ToneGenerator.TONE_SUP_ERROR)
            notifyPhoneControlOff(this)
            return true
        }
        var ok = svc.performGlobalAction(action)
        if (!ok) { SystemClock.sleep(250); ok = svc.performGlobalAction(action) }
        Log.i(TAG, "quick command $cmd: $ok")
        beep(if (ok) android.media.ToneGenerator.TONE_PROP_ACK else android.media.ToneGenerator.TONE_SUP_ERROR)
        return true
    }

    /**
     * "Соню, бери" / "Соню, доставлено": presses the button in the courier app (Glovo, Bolt) right away, offline.
     * Only when the courier app is on the screen; a high tone = done, a low tone + a short phrase = not found.
     */
    /**
     * "Соню, пауза / далі / назад / гучніше / тихіше / продовжи": done instantly without a voice call (which would
     * hear the music too), through the player itself when Sofia has notification access, else media keys.
     */
    private fun runMusic(cmd: QuickCommand) {
        val action = when (cmd) {
            QuickCommand.PAUSE -> "pause"; QuickCommand.PLAY -> "play"; QuickCommand.NEXT -> "next"
            QuickCommand.PREVIOUS -> "previous"; QuickCommand.LOUDER -> "louder"; else -> "quieter"
        }
        scope.launch {
            val r = runCatching { (application as MiaApp).container.skills.execute(com.mia.ai.skills.SofiaSkills.TOOL_MEDIA, mapOf("action" to action)) }
                .getOrElse { "failed: ${it.message}" }
            Log.i(TAG, "music quick command $cmd: $r")
            beep(if (r.startsWith("failed") || r.startsWith("Unknown")) android.media.ToneGenerator.TONE_SUP_ERROR else android.media.ToneGenerator.TONE_PROP_ACK)
        }
    }

    private fun runCourier(cmd: QuickCommand) {
        val action = if (cmd == QuickCommand.ACCEPT) com.mia.ai.courier.CourierControl.Action.ACCEPT
        else com.mia.ai.courier.CourierControl.Action.DELIVERED
        scope.launch {
            val r = com.mia.ai.courier.CourierControl.perform(this@WakeWordService, action, openIfHidden = false)
            Log.i(TAG, "courier quick command $cmd: $r")
            if (r.startsWith("Pressed")) beep(android.media.ToneGenerator.TONE_PROP_ACK)
            else {
                beep(android.media.ToneGenerator.TONE_SUP_ERROR)
                val say = if (com.mia.ai.phone.SofiaAccessibilityService.instance == null) "Увімкни керування телефоном у налаштуваннях Софії."
                else "Не бачу кнопки «${action.uk}»."
                runCatching { (application as MiaApp).container.tts.speak(say) }
            }
        }
    }

    private fun beep(tone: Int) = runCatching {
        val g = android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 60)
        g.startTone(tone, 200)
        main.postDelayed({ g.release() }, 500)
    }

    override fun onDestroy() {
        cancelPending()
        main.removeCallbacksAndMessages(null)
        pauseListening()
        running = false
        runCatching { model?.close() }
        model = null
        runCatching { speaker?.close() }
        speaker = null
        scope.cancel()
        super.onDestroy()
    }

    /** One thing the wake word listener heard, and what it did about it. */
    data class Heard(val text: String, val outcome: Outcome, val similarity: Float? = null, val threshold: Float? = null,
                     val at: Long = System.currentTimeMillis()) {
        enum class Outcome { HEARD, OTHER_VOICE, ASLEEP, NO_NAME }
    }

    /** What a quick command said after the name does. */
    enum class QuickCommand { HOME, BACK, SLEEP, WAKE, ACCEPT, DELIVERED, PAUSE, PLAY, NEXT, PREVIOUS, LOUDER, QUIETER }

    companion object {
        private const val TAG = "WakeWord"
        private const val CHANNEL = "sofia_wake_word"
        private const val NOTIFICATION_ID = 4712
        private const val ACTION_STOP = "com.mia.ai.STOP_WAKE_WORD"
        private const val ACTION_RESUME = "com.mia.ai.RESUME_WAKE_WORD"
        private const val ALERT_CHANNEL = "sofia_wake_alerts"
        private const val ALERT_ID = 4713

        private val MUSIC_COMMANDS = setOf(QuickCommand.PAUSE, QuickCommand.PLAY, QuickCommand.NEXT, QuickCommand.PREVIOUS,
            QuickCommand.LOUDER, QuickCommand.QUIETER)

        @Volatile var running = false
            private set

        /** What the wake word listener heard last: shown in settings as a hearing check. */
        val heard = kotlinx.coroutines.flow.MutableStateFlow<Heard?>(null)

        /** Forms of her name that wake her: Софія / Софіє / Софійко, and the short Соня / Соню / Сонечко. */
        val WAKE_FORMS = listOf(
            "софія", "софіє", "софію", "софі", "софійко", "софійка", "соня", "соню", "сонь", "соні",
            "сонечко", "сонечка", "сонько", "сонька", "сонюшка",
        )
        private val SHORT_FORMS = setOf("соня", "соню", "сонь", "соні", "сонечко", "сонечка", "сонько", "сонька", "сонюшка", "софі")

        /** Words for "close the app / go home" and "back" said right after her name. */
        private val HOME_WORDS = listOf(
            "закрий", "закрити", "закривай", "вийди", "вийти", "виходь",
            "додому", "згорни", "згорнути", "зверни", "головний", "головну", "головна", "сховай", "прибери",
            "робочий", "робочого", "стіл", "екран",
            "закрой", "выйди", "выйти", "домой", "главный",
        )
        private val BACK_WORDS = listOf("назад")
        /** Courier: "Соню, бери" → accept the order, "Соню, доставлено" → delivered (in Glovo / Bolt). */
        private val ACCEPT_WORDS = listOf("бери", "беру", "візьми", "прийми", "приймай", "бери", "бери-бери", "возьми", "прими", "принимай")
        private val DELIVERED_WORDS = listOf("доставлено", "доставив", "доставила", "доставил", "віддав", "віддала")
        /** "Соню, спи / не слухай / помовч" → sleep mode; "Соню, прокинься / слухай" → back. */
        private val SLEEP_WORDS = listOf("спи", "засинай", "поспи", "відпочинь", "помовч", "замовкни", "мовчи", "відпочивай")
        /** Music, right here on the phone, over the playing music: "Соню, пауза / далі / гучніше". */
        private val PAUSE_WORDS = listOf("пауза", "паузу", "стоп", "зупини", "зупинись")
        private val PLAY_WORDS = listOf("продовжи", "продовжуй", "грай", "граю", "відтвори", "play")
        private val NEXT_WORDS = listOf("далі", "наступна", "наступну", "наступний", "пропусти", "скіпни", "дальше", "следующая")
        private val PREVIOUS_WORDS = listOf("попередня", "попередню", "попередній", "предыдущая")
        private val LOUDER_WORDS = listOf("гучніше", "голосніше", "громче")
        private val QUIETER_WORDS = listOf("тихіше", "потихіше", "тише")
        private val MUSIC_WORDS get() = PAUSE_WORDS + PLAY_WORDS + NEXT_WORDS + PREVIOUS_WORDS + LOUDER_WORDS + QUIETER_WORDS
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

        /**
         * The phrase is just "<name> <command>" ("Соню, закрий", "Соню, на головний екран", "Соня, зайди на робочий
         * стіл"): a command word among the first three words after her name, and nothing long around it.
         */
        fun commandRightAfterName(voskJson: String): Boolean {
            val text = Regex("\"(?:text|partial)\"\\s*:\\s*\"([^\"]*)\"").find(voskJson)?.groupValues?.get(1) ?: return false
            val words = text.lowercase().split(Regex("[^\\p{L}-]+")).filter { it.isNotEmpty() && it != "[unk]" && it != "unk" }
            val name = words.indexOfFirst { isWakeWord("{\"text\" : \"$it\"}") }
            if (name < 0 || words.size > name + 5) return false
            val cmds = HOME_WORDS + BACK_WORDS + ACCEPT_WORDS + DELIVERED_WORDS + MUSIC_WORDS
            return words.drop(name + 1).take(3).any { it in cmds }
        }

        /** "соню закрий" → HOME, "софіє назад" → BACK, anything else → null (a voice call). */
        fun quickCommand(voskJson: String): QuickCommand? {
            val words = voskJson.substringAfter(':', "").lowercase().split(Regex("[^\\p{L}]+"))
            val notListen = words.zipWithNext().any { (a, b) -> a == "не" && b in setOf("слухай", "слухати") }
            return when {
                notListen || words.any { it in SLEEP_WORDS } -> QuickCommand.SLEEP
                words.any { it in WAKE_WORDS } -> QuickCommand.WAKE
                words.any { it in ACCEPT_WORDS } -> QuickCommand.ACCEPT
                words.any { it in DELIVERED_WORDS } -> QuickCommand.DELIVERED
                words.any { it in HOME_WORDS } -> QuickCommand.HOME
                words.any { it in BACK_WORDS } -> QuickCommand.BACK
                words.any { it in PAUSE_WORDS } -> QuickCommand.PAUSE
                words.any { it in NEXT_WORDS } -> QuickCommand.NEXT
                words.any { it in PREVIOUS_WORDS } -> QuickCommand.PREVIOUS
                words.any { it in LOUDER_WORDS } -> QuickCommand.LOUDER
                words.any { it in QUIETER_WORDS } -> QuickCommand.QUIETER
                words.any { it in PLAY_WORDS } -> QuickCommand.PLAY
                else -> null
            }
        }

        /** Vosk grammar of the wake forms the model knows, or null when it has no word list (free mode). */
        fun buildGrammar(vocabulary: Set<String>?): String? {
            if (vocabulary == null) return null
            val known = WAKE_FORMS.filter { it in vocabulary }.distinct()
            if (known.isEmpty()) return null
            val commands = (HOME_WORDS + BACK_WORDS + SLEEP_WORDS + WAKE_WORDS + ACCEPT_WORDS + DELIVERED_WORDS + MUSIC_WORDS + "не").distinct().filter { it in vocabulary }
            return (known + commands + "[unk]").joinToString(",", "[", "]") { "\"$it\"" }
        }

        /** Sofia's name in a Vosk result like {"partial" : "привіт софіє"}. */
        fun isWakeWord(voskJson: String): Boolean {
            val text = voskJson.substringAfter(':', "").lowercase()
            return text.split(Regex("[^\\p{L}]+")).any { w ->
                val n = AppMatcher.normalize(w)
                // "софія", "софіє", "софійко" — but not "софі"/"софа"/"софу" (a sofa).
                (n.startsWith("софі") && n.length in 5..8) ||
                    // "соня", "сонь", "сонечко", "софі" — but not "сон"/"сонце"/"сонний"/"софа".
                    n in SHORT_FORMS
            }
        }

        @Volatile private var startPending = false
        @Volatile private var stopRequested = false

        fun start(context: Context): Boolean {
            // Android needs RECORD_AUDIO for a microphone service; without it starting would close the app.
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) return false
            stopRequested = false
            val ok = runCatching { ContextCompat.startForegroundService(context, Intent(context, WakeWordService::class.java)) }.isSuccess
            if (ok && !running) startPending = true
            return ok
        }

        /**
         * Android 14+ refuses a microphone service started while no Sofia screen is visible (it throws), and
         * an app whose service was refused that way can be closed by Android. Then we only ask for a tap.
         */
        private fun canStartFromHere(): Boolean =
            Build.VERSION.SDK_INT < 34 || runCatching {
                androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            }.getOrDefault(false)
        /** "Phone control is off (or stopped by Android): tap to turn it on." Opens Accessibility settings. */
        fun notifyPhoneControlOff(context: Context) {
            val stopped = com.mia.ai.phone.SofiaAccessibilityService.enabledInSettings(context)
            notifyAlert(
                context,
                context.getString(if (stopped) R.string.phone_control_stopped_notice else R.string.phone_control_off_notice),
                PendingIntent.getActivity(
                    context, 8, Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        }

        /** "Sofia stopped listening — tap to turn it back on." */
        fun postResumeNotice(context: Context) = notifyAlert(context,
            context.getString(R.string.wake_resume),
            PendingIntent.getForegroundService(
                context, 6, Intent(context, WakeWordService::class.java).setAction(ACTION_RESUME),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )

        fun notifyAlert(context: Context, text: String, tap: PendingIntent? = null) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, context.getString(R.string.wake_alert_channel), NotificationManager.IMPORTANCE_DEFAULT))
            val open = tap ?: PendingIntent.getActivity(
                context, 7, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val n = NotificationCompat.Builder(context, ALERT_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.mia_name))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            runCatching { nm.notify(ALERT_ID, n) }
        }


        /**
         * Brings the listener back by itself when Android restarts Sofia's helpers (phone control, or
         * Sofia as the phone's assistant) after the phone closed the app or restarted. If Android does
         * not allow the microphone then, the user gets a "tap to turn it back on" notification.
         */
        fun startIfEnabled(context: Context) {
            if (running) return
            val app = context.applicationContext as? MiaApp ?: return
            app.container.appScope.launch {
                val ok = runCatching { app.container.settings.current().wakeWord }.getOrDefault(false) &&
                    WakeModel.isReady(context) &&
                    ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                if (!ok || running) return@launch
                val started = withContext(Dispatchers.Main) { canStartFromHere() && start(context) }
                if (!started) postResumeNotice(context)
            }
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
            // Stopping before the service showed its notification crashes the app: let it stop itself then.
            if (startPending) { stopRequested = true; return }
            runCatching { context.stopService(Intent(context, WakeWordService::class.java)) }
        }
    }
}
