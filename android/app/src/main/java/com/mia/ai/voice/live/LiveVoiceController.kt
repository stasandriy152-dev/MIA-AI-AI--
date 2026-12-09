package com.mia.ai.voice.live

import android.os.SystemClock
import android.util.Log
import com.mia.ai.AppContainer
import com.mia.ai.ai.Cue
import com.mia.ai.ai.ConversationCues
import com.mia.ai.ai.ErrorKind
import com.mia.ai.ai.LiveSessionRequest
import com.mia.ai.ai.LiveTicket
import com.mia.ai.ai.LlmException
import com.mia.ai.data.db.Roles
import com.mia.ai.data.db.Sources
import com.mia.ai.data.settings.ApiMode
import com.mia.ai.data.settings.LiveProvider
import com.mia.ai.voice.LipFrame
import com.mia.ai.voice.Viseme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit

enum class LiveStatus { IDLE, CONNECTING, RECONNECTING, LISTENING, USER_SPEAKING, THINKING, SPEAKING, FAILED }

/** Why the live voice could not run. The screen turns it into a message and may switch to backup mode. */
enum class LiveErrorKind { NOT_CONFIGURED, DIRECT_MODE, OLD_SERVER, AUTH, NETWORK, RATE_LIMIT, MIC, OTHER }

data class LiveError(val kind: LiveErrorKind, val detail: String = "")

/** One line of the conversation shown on the voice screen. */
data class LiveLine(val id: Long, val fromUser: Boolean, val text: String, val done: Boolean)

data class LiveState(
    val status: LiveStatus = LiveStatus.IDLE,
    val lines: List<LiveLine> = emptyList(),
    val muted: Boolean = false,
    val provider: String? = null,
    val error: LiveError? = null,
) {
    val inCall: Boolean get() = status != LiveStatus.IDLE && status != LiveStatus.FAILED
}

/**
 * Live voice conversation with Sofia: Gemini Live (free) or OpenAI Realtime, chosen by the backend.
 *
 * Flow: backend mints a single-use token → WebSocket to the voice model → the microphone streams in,
 * Sofia's voice streams out. The service detects when the user stops talking (VAD), answers, and stops
 * immediately when the user talks over her. Both sides' transcripts are saved to the chat history in
 * Room and feed Sofia's long-term memory like typed messages. Dropped connections are resumed.
 */
class LiveVoiceController(private val c: AppContainer, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = _state.asStateFlow()

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    private val wsClient by lazy {
        c.httpClient.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build()
    }
    private val callAudio = CallAudio(c.appContext)

    private var job: Job? = null
    @Volatile private var socket: WebSocket? = null
    private var protocol: LiveProtocol? = null
    private var audio: LiveAudio? = null
    private val events = Channel<Any>(Channel.UNLIMITED)

    @Volatile private var ready = false
    private var conversationId = 0L
    private var resumeHandle: String? = null
    private var greeted = false

    // Current turn
    private val userBuf = StringBuilder()
    private val sofiaBuf = StringBuilder()
    private var userLineId = -1L
    private var sofiaLineId = -1L
    private var nextLineId = 1L
    private var awaitingReply = false
    /** Tools being run right now (the server waits for their results, so silence is fine then). */
    private val toolsRunning = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var dropReply = false
    private var sessionReadyAt = 0L
    private var lastUserTextAt = 0L
    private var replyStarted = false
    private var moodShown = false

    private object Ticker

    // Transcripts are written to Room strictly in order, one after another.
    private val saves = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val saver = c.appScope.launch { for (save in saves) runCatching { save() }.onFailure { Log.w(TAG, "save failed: ${it.message}") } }

    /** Call when the screen is gone for good: pending transcripts are still written. */
    fun release() {
        val running = job
        stop()
        c.appScope.launch { running?.join(); saves.close() }
    }

    /** Mouth state for the 3D avatar, from the audio coming out of the speaker. */
    fun lipFrame(): LipFrame {
        val a = audio ?: return LipFrame.SILENT
        val level = a.voiceLevel()
        if (level < 0.06f) return LipFrame(level, Viseme.SIL)
        val v = MOUTH[((SystemClock.elapsedRealtime() / 110) % MOUTH.size).toInt()]
        return LipFrame(level, v)
    }

    /** Microphone loudness 0..1 for the voice wave. */
    fun micLevel(): Float = audio?.micLevel ?: 0f

    /** Sofia's voice loudness 0..1 for the voice wave. */
    fun voiceLevel(): Float = audio?.voiceLevel() ?: 0f

    /** True when the call was started hands-free (wake word / assistant button): it ends by itself when idle. */
    @Volatile private var autoEnd = false
    /** Another app was opened: the mic is off and the call ends after Sofia's short confirmation. */
    @Volatile private var handingOff = false
    private var lastActivityAt = 0L

    /**
     * Speech recorded by the wake word listener (16 kHz PCM) since just before Sofia's name; taking it also
     * frees the microphone for the call. Sent to the model first, so a request said together with the name
     * ("Соню, вийди з телеграму") is heard and done instead of lost.
     */
    @Volatile private var preRoll: (() -> ByteArray?)? = null

    /** The call was started by the wake word (not a tap): Sofia never speaks first, she only answers. */
    @Volatile private var byWakeWord = false
    /** Last time the user really said something (a transcript with letters). Calls without it end by themselves. */
    @Volatile private var lastUserWordsAt = 0L
    private var heardWords = false
    private var callStartedAt = 0L

    fun start(autoEnd: Boolean = false, preRoll: (() -> ByteArray?)? = null, byWakeWord: Boolean = false) {
        if (job?.isActive == true) { preRoll?.invoke(); return }
        this.preRoll = preRoll
        this.autoEnd = autoEnd
        this.byWakeWord = byWakeWord
        handingOff = false
        // Calling Sofia by a tap (button, bubble, widget) wakes her from sleep mode. The wake word listener never
        // starts a call while she sleeps.
        if (com.mia.ai.assistant.WakeWordService.isAsleep(c.appContext)) com.mia.ai.assistant.WakeWordService.setAsleep(c.appContext, false)
        lastActivityAt = SystemClock.elapsedRealtime()
        callStartedAt = lastActivityAt
        lastUserWordsAt = lastActivityAt
        heardWords = false
        resumeHandle = null
        greeted = false
        _state.update { LiveState(status = LiveStatus.CONNECTING, lines = it.lines.takeLast(MAX_LINES)) }
        job = scope.launch { runCall() }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    fun setMuted(muted: Boolean) {
        audio?.micEnabled = !muted && !handingOff
        _state.update { it.copy(muted = muted) }
    }

    /** Stops Sofia mid-sentence (the user can also simply start talking). */
    fun interrupt() {
        val p = protocol ?: return
        if (!_speaking.value && !awaitingReply) return
        audio?.flush()
        p.interrupt().forEach { socket?.send(it) }
        events.trySend(LiveEvent.Interrupted)
        dropReply = true
    }

    fun clearError() = _state.update { it.copy(error = null) }

    // ------------------------------------------------------------------ camera ("що ти бачиш?")

    /** Camera Sofia is looking through during the call: null = off, true = front (selfie), false = back. */
    private val _camera = MutableStateFlow<Boolean?>(null)
    val camera: StateFlow<Boolean?> = _camera.asStateFlow()
    @Volatile private var lastFrameAt = 0L

    /** Turns the camera on or off from the voice screen's button. */
    fun setCamera(front: Boolean?) {
        _camera.value = if (_state.value.inCall) front else null
        if (front != null && ready) {
            protocol?.greeting(CAMERA_ON_NOTE)?.forEach { socket?.send(it) }
        }
    }

    /** A camera picture from the voice screen; sent to the voice model at its own pace. */
    fun sendFrame(jpeg: ByteArray) {
        val p = protocol ?: return
        if (!ready || _camera.value == null) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastFrameAt < p.frameIntervalMs) return
        lastFrameAt = now
        lastActivityAt = now
        p.image(jpeg).forEach { socket?.send(it) }
    }

    /** The look_through_camera tool: shows the voice screen with the camera. */
    private fun cameraTool(args: Map<String, String>): String {
        val on = args["on"]?.trim()?.lowercase() != "false"
        if (!on) { _camera.value = null; return "Camera is off." }
        val front = args["front"]?.trim()?.lowercase() == "true"
        _camera.value = front
        lastFrameAt = 0L
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(c.appContext, android.Manifest.permission.CAMERA) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val foreground = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        // The camera only works on Sofia's own screen: bring it to the front (without ending the call).
        val open = android.content.Intent(c.appContext, com.mia.ai.MainActivity::class.java)
            .putExtra(com.mia.ai.MainActivity.EXTRA_OPEN_VOICE, true)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val shown = runCatching {
            val service = com.mia.ai.phone.SofiaAccessibilityService.instance
            when {
                service != null -> { service.startActivity(open); true }
                foreground -> { c.appContext.startActivity(open); true }
                else -> false
            }
        }.getOrDefault(false)
        return when {
            !shown -> "The camera works only on Sofia's screen. Ask the user to open Sofia AI (phone control is off, so you can't open it yourself)."
            !granted -> "The camera is opening on Sofia's screen; the user must allow camera access first. Then pictures arrive: describe what you see."
            else -> "Camera is on (${if (front) "front" else "back"}). Pictures arrive in a second: look and describe what you see, briefly and naturally."
        }
    }

    // ------------------------------------------------------------------ call loop

    private suspend fun runCall() {
        var attempts = 0
        var everConnected = false
        try {
            callAudio.start()
            // Keeps the call alive when the user switches to another app (shows a notification).
            if (!com.mia.ai.assistant.WakeWordService.running) LiveCallService.start(c.appContext)
            while (true) {
                sessionReadyAt = 0L
                val result = try {
                    connectOnce()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LlmException) {
                    Failure(mapError(e))
                } catch (e: Exception) {
                    Log.w(TAG, "live call failed: ${e.message}")
                    Failure(if (e is IllegalStateException && e.message?.contains("Microphone") == true) LiveError(LiveErrorKind.MIC) else LiveError(LiveErrorKind.NETWORK, e.message ?: ""))
                }
                if (sessionReadyAt > 0) {
                    everConnected = true
                    // A call that worked for a while gets a fresh set of reconnect attempts.
                    if (SystemClock.elapsedRealtime() - sessionReadyAt > 30_000) attempts = 0
                }
                val error = (result as? Failure)?.error
                // Configuration problems and refused access are not fixed by retrying.
                val retryable = error == null || error.kind == LiveErrorKind.NETWORK || error.kind == LiveErrorKind.OTHER
                if (!retryable || (!everConnected && error != null) || attempts >= MAX_RECONNECTS) {
                    finishTurn(interrupted = true)
                    _state.update { it.copy(status = LiveStatus.FAILED, error = error ?: LiveError(LiveErrorKind.NETWORK)) }
                    return
                }
                // Reconnect only a conversation that is really going on. A call nobody talks to (or that is
                // ending, or Sofia was put to sleep) just ends: a reconnect must never wake her up by itself.
                val quietFor = SystemClock.elapsedRealtime() - lastUserWordsAt
                if (handingOff || com.mia.ai.assistant.WakeWordService.isAsleep(c.appContext) || quietFor > idleLimitMs()) {
                    Log.i(TAG, "not reconnecting: call is idle or ending")
                    finishTurn(interrupted = true)
                    return
                }
                attempts++
                _state.update { it.copy(status = LiveStatus.RECONNECTING) }
                delay(if (result is GoingAway) 0L else 800L * attempts)
            }
        } finally {
            withContext(NonCancellable) {
                preRoll = null
                teardown()
                callAudio.stop()
                LiveCallService.stop(c.appContext)
                finishTurn(interrupted = true)
                _speaking.value = false
                _camera.value = null
                if (_state.value.status != LiveStatus.FAILED) _state.update { it.copy(status = LiveStatus.IDLE) }
            }
        }
    }

    private sealed interface Outcome
    private object Connected : Outcome
    private object GoingAway : Outcome
    private class Failure(val error: LiveError) : Outcome

    /** One WebSocket connection. Returns when it ends (or throws if it could not start). */
    private suspend fun connectOnce(): Outcome {
        val s = c.settings.current()
        if (!s.isConfigured) return Failure(LiveError(LiveErrorKind.NOT_CONFIGURED))
        if (s.apiMode != ApiMode.BACKEND) return Failure(LiveError(LiveErrorKind.DIRECT_MODE))
        conversationId = c.chat.activeConversationId()

        val instructions = c.promptBuilder.voicePrompt(s, conversationId)
        val ticket: LiveTicket = c.llm.liveSession(
            LiveSessionRequest(
                provider = when (s.liveProvider) { LiveProvider.GEMINI -> "gemini"; LiveProvider.OPENAI -> "openai"; LiveProvider.AUTO -> null },
                voice = s.liveVoice,
                language = s.language,
                instructions = instructions,
                fast = s.liveEconomy,
            )
        )
        val p: LiveProtocol = if (ticket.provider == "openai") OpenAiRealtimeProtocol()
        else GeminiLiveProtocol(ticket.model, s.geminiVoice, instructions, resumeHandle,
            com.mia.ai.voice.SpeechInput.languageTag(s.language))
        protocol = p
        _state.update { it.copy(provider = ticket.provider) }

        val a = LiveAudio(p.micRate) { pcm -> if (ready) socket?.send(p.audio(pcm)) }
        a.micEnabled = !_state.value.muted && !handingOff
        audio = a
        ready = false
        while (events.tryReceive().isSuccess) { /* drop leftovers of the previous connection */ }

        socket = wsClient.newWebSocket(p.request(ticket), listener)
        try {
            val first = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { awaitReady() }
                ?: return Failure(LiveError(LiveErrorKind.NETWORK, "timeout"))
            if (first is Failure) return first
            // Take the wake word's recording (this also releases its microphone) before opening ours.
            val pre = preRoll?.let { take -> preRoll = null; runCatching { take() }.getOrNull() }
            a.start()
            callAudio.route()
            ready = true
            sessionReadyAt = SystemClock.elapsedRealtime()
            _state.update { it.copy(status = LiveStatus.LISTENING, error = null) }
            val reconnected = greeted
            if (reconnected) {
                // A reconnect (silent stall, lost microphone, server hand-over): the resumed session must not
                // start talking on its own. Anything it says is dropped until the user speaks again.
                finishTurn(interrupted = true)
                dropReply = true
                awaitingReply = false
            }
            if (pre != null && pre.size >= MIN_PRE_ROLL_BYTES) {
                // The user's own words come first: the model hears «Соню, …» and answers or acts on it.
                greeted = true
                val pcm = com.mia.ai.assistant.resamplePcm16(pre, com.mia.ai.assistant.WakeMic.RATE, p.micRate)
                val chunk = p.micRate / 10 * 2 // 100 ms
                var i = 0
                while (i < pcm.size) {
                    val end = minOf(pcm.size, i + chunk)
                    socket?.send(p.audio(pcm.copyOfRange(i, end)))
                    i = end
                }
                lastUserTextAt = SystemClock.elapsedRealtime()
                dropReply = false
            } else if (!greeted && resumeHandle == null) {
                greeted = true
                // Called by her name: the beep already said "I hear you". She stays quiet and waits for the
                // user's words, so a false wake-up (noise taken for «Соню») never makes her talk.
                if (!byWakeWord) {
                    p.greeting(if (autoEnd) WAKE_GREETING else GREETING).forEach { socket?.send(it) }
                    awaitingReply = true
                }
            }
            val ticker = scope.launch { while (isActive) { delay(100); events.trySend(Ticker) } }
            try {
                return eventLoop()
            } finally {
                ticker.cancel()
            }
        } finally {
            teardown()
        }
    }

    private suspend fun awaitReady(): Outcome {
        while (true) {
            when (val e = events.receive()) {
                LiveEvent.Ready -> return Connected
                is LiveEvent.Error -> return Failure(classify(e.message))
                is CloseInfo -> return Failure(classify(e.reason, e.code))
                is LiveEvent.ResumeHandle -> resumeHandle = e.handle
                else -> {}
            }
        }
    }

    private suspend fun eventLoop(): Outcome {
        var lastServerAt = SystemClock.elapsedRealtime()
        while (true) {
            val e = events.receive()
            val now = SystemClock.elapsedRealtime()
            if (e != Ticker) lastServerAt = now
            // Watchdogs: a call that silently stopped working used to sit there "thinking" for good, holding the
            // microphone (so «Соню» couldn't be heard either). Reconnect instead (the conversation is resumed).
            if (e == Ticker) {
                if (awaitingReply && toolsRunning.get() == 0 && now - lastServerAt > STALL_MS) {
                    Log.w(TAG, "no answer for ${STALL_MS / 1000} s: reconnecting")
                    finishTurn(interrupted = true)
                    return Failure(LiveError(LiveErrorKind.NETWORK, "stalled"))
                }
                if (audio?.micDead == true) {
                    Log.w(TAG, "microphone lost: reconnecting with a fresh one")
                    return Failure(LiveError(LiveErrorKind.NETWORK, "mic lost"))
                }
            }
            when (e) {
                Ticker -> refreshStatus()
                AudioSeen -> if (!dropReply) startReply()
                is CloseInfo -> {
                    Log.i(TAG, "socket closed: ${e.code} ${e.reason}")
                    finishTurn(interrupted = true)
                    return if (e.code == 1000 && e.reason.isEmpty()) GoingAway else Failure(classify(e.reason, e.code))
                }
                LiveEvent.GoAway -> { finishTurn(interrupted = true); return GoingAway }
                is LiveEvent -> handle(e)
            }
        }
    }

    private fun handle(e: LiveEvent) {
        when (e) {
            is LiveEvent.Audio -> if (!dropReply) startReply() // already played (or arrived before the call was ready)
            LiveEvent.UserSpeechStarted -> lastUserTextAt = SystemClock.elapsedRealtime()
            is LiveEvent.UserText -> {
                // Transcripts can arrive a little after Sofia started answering, so the user's words are
                // stored together with her reply at the end of the turn (barge-in comes as Interrupted).
                lastUserTextAt = SystemClock.elapsedRealtime()
                if (e.text.any { it.isLetter() }) { lastUserWordsAt = lastUserTextAt; heardWords = true }
                if (e.full) { userBuf.setLength(0); userBuf.append(e.text) } else userBuf.append(e.text)
                if (!replyStarted) { awaitingReply = true; dropReply = false }
                userLineId = upsertLine(userLineId, fromUser = true, text = userBuf.toString().trim(), done = e.full || replyStarted)
            }
            is LiveEvent.SofiaText -> if (!dropReply) {
                startReply()
                sofiaBuf.append(e.text)
                if (!moodShown && sofiaBuf.length > 25) {
                    val m = com.mia.ai.skills.VoiceMood.detect(sofiaBuf.toString())
                    if (m != com.mia.ai.ai.Mood.NEUTRAL) { moodShown = true; c.brain.setMood(m) }
                }
                sofiaLineId = upsertLine(sofiaLineId, fromUser = false, text = sofiaBuf.toString().trim(), done = false)
            }
            LiveEvent.Interrupted -> {
                audio?.flush()
                if (replyStarted || sofiaBuf.isNotEmpty()) finishTurn(interrupted = true)
            }
            LiveEvent.TurnComplete -> {
                finishTurn(interrupted = dropReply)
                dropReply = false
            }
            is LiveEvent.ResumeHandle -> resumeHandle = e.handle
            is LiveEvent.ToolCall -> if (e.name == com.mia.ai.phone.PhoneActions.TOOL_END_CALL) {
                protocol?.toolResult(e.id, e.name, "The conversation ends after your goodbye.")?.forEach { socket?.send(it) }
                endAfterSpeech()
            } else if (e.name == com.mia.ai.phone.PhoneActions.TOOL_SLEEP) {
                // Stop hearing the user right away; only "Соню, прокинься" wakes her (needs the wake word on).
                handingOff = true
                audio?.micEnabled = false
                com.mia.ai.assistant.WakeWordService.setAsleep(c.appContext, true)
                protocol?.toolResult(e.id, e.name, "Sleep mode is on; the call ends after your short line.")?.forEach { socket?.send(it) }
                endAfterSpeech()
            } else {
                lastActivityAt = SystemClock.elapsedRealtime()
                val p = protocol
                val ws = socket
                Log.i(TAG, "tool call ${e.name}")
                toolsRunning.incrementAndGet()
                scope.launch {
                  try {
                    val before = SystemClock.elapsedRealtime()
                    var result = when {
                        e.name == com.mia.ai.skills.SofiaSkills.TOOL_CAMERA -> cameraTool(e.args)
                        c.skills.handles(e.name) -> c.skills.execute(e.name, e.args)
                        com.mia.ai.courier.CourierTools.handles(e.name) -> com.mia.ai.courier.CourierTools.execute(c.appContext, e.name, e.args)
                        else -> c.phone.execute(e.name, e.args)
                    }
                    // Courier at the wheel: after pressing a button she confirms in a word and hangs up.
                    val pressed = com.mia.ai.courier.CourierTools.endsCall(e.name, result)
                    // Another app (TikTok, YouTube, a phone call...) is now on screen and may play sound. Sofia
                    // stops listening right away, so she doesn't take that sound for the user talking to her,
                    // confirms in a few words and hangs up. "Софіє" (wake word) calls her back.
                    val launched = e.name !in STAY_TOOLS && e.name !in com.mia.ai.skills.SofiaSkills.STAY &&
                        e.name !in com.mia.ai.courier.CourierTools.STAY && c.phone.lastLaunchAt >= before
                    // The call goes on in the other app (the user asked for that): only if the app starts playing
                    // sound (video, music) she hangs up after a moment, so she doesn't take that sound for the user.
                    // A phone call (the line needs the microphone) and navigation (it talks) still end the call.
                    val leaves = launched && (e.name == com.mia.ai.phone.PhoneActions.TOOL_CALL || e.name == com.mia.ai.phone.PhoneActions.TOOL_NAVIGATE)
                    val handOff = pressed || leaves
                    if (leaves) {
                        handingOff = true
                        audio?.micEnabled = false
                        result += " The voice call ends now: confirm in 2–4 words only, no questions."
                    } else if (launched) {
                        result += " The app is now on the screen. The call goes on: confirm in a few words and keep listening to the user."
                        val call = job
                        scope.launch {
                            delay(3500)
                            val music = runCatching { c.appContext.getSystemService(android.media.AudioManager::class.java).isMusicActive }.getOrDefault(false)
                            if (job == call && music) {
                                Log.i(TAG, "the opened app plays sound: ending the call")
                                handingOff = true
                                audio?.micEnabled = false
                                endAfterSpeech()
                            }
                        }
                    }
                    if (pressed) {
                        handingOff = true
                        audio?.micEnabled = false
                        result += " Done; the voice call ends now: confirm in 1–3 words only (e.g. \"Прийняла!\", \"Готово\"), no questions."
                    }
                    if (p != null && ws != null && ws == socket) p.toolResult(e.id, e.name, result).forEach { ws.send(it) }
                    if (handOff) endAfterSpeech()
                  } finally {
                    toolsRunning.decrementAndGet()
                    lastActivityAt = SystemClock.elapsedRealtime()
                  }
                }
            }
            is LiveEvent.Error -> {
                Log.w(TAG, "service error: ${e.message}")
                _state.update { it.copy(error = classify(e.message).takeIf { k -> k.kind != LiveErrorKind.OTHER } ?: LiveError(LiveErrorKind.OTHER, e.message)) }
            }
            LiveEvent.Ready, LiveEvent.GoAway -> {}
        }
    }

    /** Hangs up once Sofia has finished saying her last words. */
    private fun endAfterSpeech() {
        val call = job
        scope.launch {
            delay(1500)
            var waited = 0
            while ((audio?.isPlaying == true || awaitingReply) && waited < 10_000) { delay(200); waited += 200 }
            delay(400)
            if (job == call) stop()
        }
    }

    /** First sound or word of Sofia's reply: the user's turn is over. */
    private fun startReply() {
        awaitingReply = false
        if (userLineId >= 0) upsertLine(userLineId, true, userBuf.toString().trim(), done = true)
        if (!replyStarted) { replyStarted = true; ConversationCues.emit(Cue.ReplyStarted) }
    }

    private fun refreshStatus() {
        val a = audio
        val playing = a?.isPlaying == true
        _speaking.value = playing
        val now = SystemClock.elapsedRealtime()
        val st = _state.value
        if (playing || awaitingReply || now - lastUserTextAt < 1000) lastActivityAt = now
        if (autoEnd && ready && now - lastActivityAt > AUTO_END_IDLE_MS) { stop(); return }
        if (ready && !handingOff) {
            // Put to sleep (by «Соню, спи» or from the notification) while a call runs: hang up right away.
            if (com.mia.ai.assistant.WakeWordService.isAsleep(c.appContext)) { Log.i(TAG, "asleep: ending the call"); stop(); return }
            val busy = playing || toolsRunning.get() > 0 || _camera.value != null
            // Woken by her name but nobody says anything: it was noise, hang up quietly.
            if (byWakeWord && !heardWords && !busy && now - callStartedAt > WAKE_NO_WORDS_MS) { Log.i(TAG, "no words after the wake word: ending"); stop(); return }
            // Nobody has talked to her for a long time (also calls started with the button): hang up, so she
            // doesn't sit listening in the background and answer noise or other people.
            if (!busy && !awaitingReply && now - lastUserWordsAt > idleLimitMs()) { Log.i(TAG, "user silent: ending the call"); stop(); return }
        }
        if (!ready || st.status == LiveStatus.RECONNECTING) return
        val status = when {
            playing -> LiveStatus.SPEAKING
            st.muted -> LiveStatus.LISTENING
            now - lastUserTextAt < 900 || (a?.micLevel ?: 0f) > 0.28f -> LiveStatus.USER_SPEAKING
            awaitingReply -> LiveStatus.THINKING
            else -> LiveStatus.LISTENING
        }
        if (status != st.status) _state.update { it.copy(status = status) }
    }

    private fun idleLimitMs() = if (autoEnd) USER_SILENT_AUTO_MS else USER_SILENT_MS

    // ------------------------------------------------------------------ transcripts → Room

    private fun finishUser() {
        val text = userBuf.toString().trim()
        userBuf.setLength(0)
        if (userLineId >= 0) upsertLine(userLineId, true, text, done = true)
        userLineId = -1
        if (text.isEmpty()) return
        val id = conversationId
        ConversationCues.emit(Cue.UserMessage(text))
        saves.trySend { c.chat.addMessage(id, Roles.USER, text, source = Sources.VOICE) }
    }

    private fun finishSofia(interrupted: Boolean) {
        val raw = sofiaBuf.toString().trim()
        sofiaBuf.setLength(0)
        val wasReply = replyStarted
        replyStarted = false
        moodShown = false
        val text = if (interrupted && raw.isNotEmpty()) "$raw…" else raw
        if (sofiaLineId >= 0) upsertLine(sofiaLineId, false, text, done = true)
        sofiaLineId = -1
        if (text.isEmpty()) { if (wasReply) ConversationCues.emit(Cue.ReplyEnded); return }
        val id = conversationId
        // Live voice has no mood tag: read it from her words so the 3D Sofia reacts with body and head.
        val mood = com.mia.ai.skills.VoiceMood.detect(raw)
        c.brain.setMood(mood)
        ConversationCues.emit(Cue.ReplyDone(text, mood))
        saves.trySend {
            c.chat.addMessage(id, Roles.ASSISTANT, text, mood.tag, Sources.VOICE)
            c.brain.afterExternalTurn(id)
        }
    }

    private fun finishTurn(interrupted: Boolean) {
        if (userBuf.isNotEmpty()) finishUser()
        finishSofia(interrupted)
        awaitingReply = false
    }

    private fun upsertLine(id: Long, fromUser: Boolean, text: String, done: Boolean): Long {
        val lineId = if (id >= 0) id else nextLineId++
        _state.update { st ->
            val line = LiveLine(lineId, fromUser, text, done)
            val idx = st.lines.indexOfFirst { it.id == lineId }
            val lines = if (idx >= 0) st.lines.toMutableList().also { it[idx] = line } else st.lines + line
            st.copy(lines = lines.filter { it.text.isNotEmpty() || !it.done }.takeLast(MAX_LINES))
        }
        return lineId
    }

    // ------------------------------------------------------------------ plumbing

    private class CloseInfo(val code: Int, val reason: String)

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (webSocket != socket) return
            protocol?.openingMessages()?.forEach { webSocket.send(it) }
        }
        override fun onMessage(webSocket: WebSocket, text: String) = deliver(webSocket, text)
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = deliver(webSocket, bytes.utf8())
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            if (webSocket == socket) events.trySend(CloseInfo(code, reason))
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (webSocket != socket) return
            val code = response?.code ?: 0
            val body = runCatching { response?.body?.string() }.getOrNull().orEmpty()
            events.trySend(CloseInfo(if (code > 0) 4000 + code else 1006, body.ifEmpty { t.message ?: "connection failed" }))
        }
    }

    private fun deliver(webSocket: WebSocket, text: String) {
        if (webSocket != socket) return
        val p = protocol ?: return
        for (e in p.parse(text)) {
            // Play audio right away (lowest latency); everything else goes through the ordered event loop.
            if (e is LiveEvent.Audio && !dropReply && ready) { audio?.play(e.pcm); events.trySend(AudioSeen) }
            else events.trySend(e)
        }
    }

    private object AudioSeen

    private fun teardown() {
        ready = false
        socket?.let { runCatching { it.close(1000, null) } }
        socket = null
        audio?.stop()
        audio = null
        _speaking.value = false
    }

    private fun classify(reason: String, code: Int = 0): LiveError {
        val r = reason.lowercase()
        return when {
            code == 4429 || "quota" in r || "rate" in r || "resource_exhausted" in r || "exhausted" in r -> LiveError(LiveErrorKind.RATE_LIMIT, reason)
            code == 4401 || code == 4403 || "api key" in r || "permission" in r || "unauthenticated" in r || "token" in r && "invalid" in r -> LiveError(LiveErrorKind.AUTH, reason)
            code == 1006 || code == 0 -> LiveError(LiveErrorKind.NETWORK, reason)
            else -> LiveError(LiveErrorKind.OTHER, reason.take(160))
        }
    }

    private fun mapError(e: LlmException) = when (e.kind) {
        ErrorKind.NOT_CONFIGURED, ErrorKind.NO_MODEL -> LiveError(LiveErrorKind.NOT_CONFIGURED)
        ErrorKind.AUTH -> LiveError(LiveErrorKind.AUTH, e.message.orEmpty())
        ErrorKind.RATE_LIMIT -> LiveError(LiveErrorKind.RATE_LIMIT, e.message.orEmpty())
        ErrorKind.NETWORK -> LiveError(LiveErrorKind.NETWORK, e.message.orEmpty())
        ErrorKind.BAD_REQUEST -> if (e.code == 404) LiveError(LiveErrorKind.OLD_SERVER) else LiveError(LiveErrorKind.OTHER, e.message.orEmpty())
        else -> LiveError(LiveErrorKind.OTHER, e.message.orEmpty())
    }

    companion object {
        private const val TAG = "LiveVoice"
        private const val MAX_LINES = 40
        private const val MAX_RECONNECTS = 3
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val AUTO_END_IDLE_MS = 40_000L
        /** Hands-free calls end after this long without a word from the user (her own talking doesn't count). */
        private const val USER_SILENT_AUTO_MS = 60_000L
        /** Calls started with the button end after this long without a word from the user. */
        private const val USER_SILENT_MS = 3 * 60_000L
        /** A wake-word call with no words at all from the user ends after this (it was noise). */
        private const val WAKE_NO_WORDS_MS = 12_000L
        /** Waiting for her answer this long with nothing at all from the server = the session hangs. */
        private const val STALL_MS = 20_000L
        /** Less than ~0.4 s of recorded speech isn't worth sending: greet instead. */
        private const val MIN_PRE_ROLL_BYTES = 16_000 * 2 * 4 / 10
        /** Tools that don't put another app in front of the user, so the conversation goes on. */
        private val STAY_TOOLS = setOf(
            com.mia.ai.phone.PhoneActions.TOOL_ALARM, com.mia.ai.phone.PhoneActions.TOOL_TIMER,
            com.mia.ai.phone.PhoneActions.TOOL_LIST_APPS,
        )
        private val MOUTH = arrayOf(Viseme.AA, Viseme.E, Viseme.O, Viseme.I, Viseme.AA, Viseme.U)
        private const val CAMERA_ON_NOTE =
            "[App event, not the user's words: the user turned on the camera so you can see. Pictures follow; say briefly what you see. Don't mention this note.]"
        private const val WAKE_GREETING =
            "[App event, not the user's words: the user just called you by name, maybe from another app. Answer with one or two words only, " +
                "like \"Так?\" or \"Слухаю\", then listen. Don't mention this note.]"
        private const val GREETING =
            "[App event, not the user's words: the voice call has just started. Greet the user briefly and warmly in your own words, " +
                "like picking up a call from someone close, and maybe ask one small question. Don't mention this note.]"
    }
}
