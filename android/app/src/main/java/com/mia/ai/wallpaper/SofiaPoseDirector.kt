package com.mia.ai.wallpaper

import kotlin.random.Random

/** One photo of the wallpaper's pose set (assets/wallpaper/poses.json). */
data class PoseInfo(
    val id: String,
    /** Poses of one group are frames of one scene (e.g. lean_1..lean_3): changing between them looks like a small move. */
    val group: String,
    val canBlink: Boolean,
    val canSmile: Boolean,
    /** Has lip patches: her lips can move with her voice in this photo. */
    val canTalk: Boolean = false,
    /** Her lips move with real photos of her talking (not drawn patches): preferred while she talks. */
    val realMouth: Boolean = false,
)

/** What the wallpaper should show right now. */
data class PoseView(
    val current: String,
    /** The pose fading in over [current], or null. */
    val next: String?,
    /** 0..1 how far [next] has faded in. */
    val fade: Float,
)

/**
 * Sofia's behaviour on the wallpaper: which photo she is in and when she changes it. Pure logic, so it is unit-tested
 * on the JVM; the engine draws and animates the photos.
 *
 * Priorities (a higher one interrupts or postpones a lower one, never two changes at once):
 * 1. Reaction to the user: tap on her face (smile and a wink, no photo change), tap elsewhere (she changes pose),
 *    double tap (greeting pose for a few seconds, then back).
 * 2. Special: a small move inside the current scene now and then (the next frame of the same group).
 * 3. Normal: a new pose every [autoIntervalS] seconds (±30 %), never one of the last few.
 * 4. Idle: the current photo breathes and blinks (done by the animator, not here).
 *
 * Changes are soft cross-fades; while one runs, new requests wait (a user one replaces a waiting automatic one).
 *
 * During a voice conversation ([setConversation]) she stays in one photo where her lips can move: nothing automatic
 * happens, and if the current photo can't talk she moves to one that can.
 */
class SofiaPoseDirector(
    poses: List<PoseInfo>,
    private val rnd: Random = Random.Default,
    startId: String? = null,
) {
    enum class Reason { USER, GREETING, SCENE, AUTO }

    private var all: List<PoseInfo> = poses
    private var enabled: List<PoseInfo> = poses

    /** Seconds between automatic pose changes; 0 = never. */
    var autoIntervalS = 45f
    /** Automatic scene moves and pose changes on/off (taps still work if [touchEnabled]). */
    var autoEnabled = true
    var touchEnabled = true
    /** The pose shown on a double tap (if enabled). */
    var greetingId = "reach_1"
    var greetingHoldS = 4f

    var current: PoseInfo = poses.firstOrNull { it.id == startId } ?: poses.first()
        private set
    private var next: PoseInfo? = null
    private var fade = 0f
    private var fadeDur = 1f
    private var pending: Pair<PoseInfo, Reason>? = null
    private var t = 0f
    private var nextAuto = 0f
    private var nextScene = 0f
    private var lastUserAt = -10f
    private var returnTo: PoseInfo? = null
    private var returnAt = 0f
    private val recent = ArrayDeque<String>()

    init { scheduleAuto(); scheduleScene() }

    /** Called when the settings change: only these poses are used (at least one stays). */
    fun setEnabled(ids: Set<String>) {
        enabled = all.filter { it.id in ids }.ifEmpty { all }
        if (current !in enabled && next == null) request(enabled.first(), Reason.USER)
    }

    /** True while a voice conversation is going on. */
    var inConversation = false
        private set

    fun setConversation(active: Boolean) {
        if (active == inConversation) return
        inConversation = active
        if (active) {
            returnTo = null
            pending = null
            val shown = next ?: current
            // Real talking photos first (if that pose is switched on), then any pose that can talk.
            val real = enabled.filter { it.canTalk && it.realMouth }
            if (real.isNotEmpty()) {
                if (shown !in real) real.randomOrNull(rnd)?.let { request(it, Reason.USER) }
            } else if (!shown.canTalk) {
                val talk = enabled.filter { it.canTalk }.ifEmpty { all.filter { it.canTalk } }
                (talk.filter { it.group == shown.group }.ifEmpty { talk }).randomOrNull(rnd)?.let { request(it, Reason.USER) }
            }
        } else {
            lastUserAt = t // a short pause before automatic changes resume
        }
    }

    val view: PoseView get() = PoseView(current.id, next?.id, fade)
    val isFading: Boolean get() = next != null

    fun update(dt: Float) {
        t += dt
        next?.let { n ->
            fade += dt / fadeDur
            if (fade >= 1f) { current = n; next = null; fade = 0f; remember(n.id) }
        }
        if (next == null) {
            pending?.let { (p, r) -> pending = null; start(p, r); return }
            returnTo?.let { back -> if (t >= returnAt) { returnTo = null; start(back, Reason.GREETING); return } }
            if (!autoEnabled || inConversation) return
            // A user reaction a moment ago: give it time before anything automatic.
            if (t - lastUserAt < 8f) return
            if (autoIntervalS > 0f && t >= nextAuto) { pickOther(differentGroup = true)?.let { start(it, Reason.AUTO) }; scheduleAuto(); scheduleScene(); return }
            if (t >= nextScene) { pickSameGroup()?.let { start(it, Reason.SCENE) }; scheduleScene() }
        }
    }

    /** Tap on an empty spot: she changes pose. Returns false when ignored (touch off, or too soon after the last tap). */
    fun onTapElsewhere(): Boolean {
        if (!touchEnabled || t - lastUserAt < 0.8f) return false
        lastUserAt = t
        if (inConversation) return true // she is talking to you: no pose change, the engine just makes her smile
        returnTo = null
        val p = pickOther(differentGroup = rnd.nextFloat() < 0.6f) ?: return false
        request(p, Reason.USER); return true
    }

    /** Tap on her face: no photo change, the engine makes her smile and wink. */
    fun onTapFace(): Boolean {
        if (!touchEnabled) return false
        lastUserAt = t; return true
    }

    /** Double tap: the greeting pose for a few seconds, then the pose she was in. */
    fun onDoubleTap(): Boolean {
        if (!touchEnabled || inConversation) return false
        lastUserAt = t
        val g = enabled.firstOrNull { it.id == greetingId } ?: all.firstOrNull { it.id == greetingId } ?: return false
        val back = next ?: current
        if (back.id == g.id) return true
        request(g, Reason.USER)
        returnTo = back; returnAt = t + greetingHoldS + FADE_USER
        return true
    }

    private fun request(p: PoseInfo, r: Reason) {
        if (next == null) start(p, r) else pending = p to r
    }

    private fun start(p: PoseInfo, r: Reason) {
        if (p.id == current.id) return
        next = p; fade = 0f
        fadeDur = when (r) {
            Reason.USER, Reason.GREETING -> FADE_USER
            Reason.SCENE -> if (p.group == current.group) FADE_SCENE else FADE_AUTO
            Reason.AUTO -> FADE_AUTO
        }
    }

    private fun remember(id: String) {
        recent.addLast(id)
        while (recent.size > RECENT) recent.removeFirst()
    }

    private fun pickOther(differentGroup: Boolean): PoseInfo? {
        val base = enabled.filter { it.id != current.id && it.id !in recent }.ifEmpty { enabled.filter { it.id != current.id } }
        val pool = if (differentGroup) base.filter { it.group != current.group }.ifEmpty { base } else base
        return pool.randomOrNull(rnd)
    }

    private fun pickSameGroup(): PoseInfo? =
        enabled.filter { it.group == current.group && it.id != current.id }.randomOrNull(rnd)

    private fun scheduleAuto() { nextAuto = t + autoIntervalS * (0.7f + 0.6f * rnd.nextFloat()) }
    private fun scheduleScene() { nextScene = t + 7f + 8f * rnd.nextFloat() }

    companion object {
        const val FADE_USER = 0.6f
        const val FADE_SCENE = 1.4f
        const val FADE_AUTO = 1.2f
        private const val RECENT = 4
    }
}
