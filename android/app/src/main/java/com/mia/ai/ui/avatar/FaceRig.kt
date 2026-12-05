package com.mia.ai.ui.avatar

import com.mia.ai.ai.Mood
import com.mia.ai.voice.LipFrame
import com.mia.ai.voice.Viseme
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Facial animation logic, independent of the renderer (unit-tested on the JVM).
 *
 * Blend shapes of the GLB are matched by name to [Shape] (ARKit 52, Oculus/RPM visemes, VRM and
 * Character Creator names). [ExpressionMixer] produces smoothed weights every frame from the mood, the
 * real lip-sync frame, listening/thinking state, a natural blink scheduler and eye gaze.
 */
enum class Shape {
    BLINK_L, BLINK_R, BLINK,
    SMILE_L, SMILE_R, SMILE,
    FROWN_L, FROWN_R,
    BROW_INNER_UP, BROW_DOWN_L, BROW_DOWN_R, BROW_OUTER_UP_L, BROW_OUTER_UP_R,
    CHEEK_SQUINT_L, CHEEK_SQUINT_R, EYE_SQUINT_L, EYE_SQUINT_R, EYE_WIDE_L, EYE_WIDE_R,
    LOOK_UP_L, LOOK_UP_R, LOOK_DOWN_L, LOOK_DOWN_R, LOOK_IN_L, LOOK_IN_R, LOOK_OUT_L, LOOK_OUT_R,
    JAW_OPEN, MOUTH_CLOSE, MOUTH_FUNNEL, MOUTH_PUCKER, MOUTH_STRETCH_L, MOUTH_STRETCH_R,
    MOUTH_PRESS_L, MOUTH_PRESS_R, MOUTH_ROLL_LOWER, MOUTH_SHRUG_UPPER,
    MOUTH_LOWER_DOWN_L, MOUTH_LOWER_DOWN_R, MOUTH_UPPER_UP_L, MOUTH_UPPER_UP_R,
    V_SIL, V_PP, V_FF, V_TH, V_DD, V_KK, V_CH, V_SS, V_NN, V_RR, V_AA, V_E, V_I, V_O, V_U,
    JOY, SORROW, SURPRISED, ANGRY;

    val isViseme: Boolean get() = name.startsWith("V_")
}

object ShapeNames {
    /** Lowercase alphanumerics of the part after the last '.', ':' or '|' (Blender/Maya prefixes). */
    fun normalize(raw: String): String =
        raw.substringAfterLast('.').substringAfterLast(':').substringAfterLast('|')
            .lowercase().filter { it.isLetterOrDigit() }

    private val aliases: Map<String, Shape> = buildMap {
        fun add(shape: Shape, vararg names: String) = names.forEach { put(it, shape) }
        fun lr(left: Shape, right: Shape, vararg stems: String) = stems.forEach { s ->
            put("${s}left", left); put("${s}l", left); put("left$s", left)
            put("${s}right", right); put("${s}r", right); put("right$s", right)
        }
        lr(Shape.BLINK_L, Shape.BLINK_R, "eyeblink", "blink", "eyeclose", "eyesclosed", "fcleyeclose", "eyeclosed")
        add(Shape.BLINK, "blink", "eyeblink", "eyesclosed", "eyesblink", "fcleyeclose", "eyeclose", "eyesclose")
        lr(Shape.SMILE_L, Shape.SMILE_R, "mouthsmile", "smile")
        add(Shape.SMILE, "smile", "mouthsmile", "fclmthsmile")
        lr(Shape.FROWN_L, Shape.FROWN_R, "mouthfrown", "frown")
        add(Shape.BROW_INNER_UP, "browinnerup", "browsinnerup", "browinnerupboth")
        lr(Shape.BROW_DOWN_L, Shape.BROW_DOWN_R, "browdown", "browlower")
        lr(Shape.BROW_OUTER_UP_L, Shape.BROW_OUTER_UP_R, "browouterup", "browraise")
        lr(Shape.CHEEK_SQUINT_L, Shape.CHEEK_SQUINT_R, "cheeksquint", "cheekraise")
        lr(Shape.EYE_SQUINT_L, Shape.EYE_SQUINT_R, "eyesquint")
        lr(Shape.EYE_WIDE_L, Shape.EYE_WIDE_R, "eyewide")
        lr(Shape.LOOK_UP_L, Shape.LOOK_UP_R, "eyelookup")
        lr(Shape.LOOK_DOWN_L, Shape.LOOK_DOWN_R, "eyelookdown")
        lr(Shape.LOOK_IN_L, Shape.LOOK_IN_R, "eyelookin")
        lr(Shape.LOOK_OUT_L, Shape.LOOK_OUT_R, "eyelookout")
        add(Shape.JAW_OPEN, "jawopen", "mouthopen", "jawdrop")
        add(Shape.MOUTH_CLOSE, "mouthclose")
        add(Shape.MOUTH_FUNNEL, "mouthfunnel")
        add(Shape.MOUTH_PUCKER, "mouthpucker", "mouthkiss")
        lr(Shape.MOUTH_STRETCH_L, Shape.MOUTH_STRETCH_R, "mouthstretch")
        lr(Shape.MOUTH_PRESS_L, Shape.MOUTH_PRESS_R, "mouthpress")
        add(Shape.MOUTH_ROLL_LOWER, "mouthrolllower")
        add(Shape.MOUTH_SHRUG_UPPER, "mouthshrugupper")
        lr(Shape.MOUTH_LOWER_DOWN_L, Shape.MOUTH_LOWER_DOWN_R, "mouthlowerdown")
        lr(Shape.MOUTH_UPPER_UP_L, Shape.MOUTH_UPPER_UP_R, "mouthupperup")
        // Oculus / Ready Player Me visemes.
        add(Shape.V_SIL, "visemesil")
        add(Shape.V_PP, "visemepp", "vexplosive", "fclmthpp")
        add(Shape.V_FF, "visemeff", "vdentallip")
        add(Shape.V_TH, "visemeth")
        add(Shape.V_DD, "visemedd")
        add(Shape.V_KK, "visemekk")
        add(Shape.V_CH, "visemech", "vaffricate")
        add(Shape.V_SS, "visemess")
        add(Shape.V_NN, "visemenn")
        add(Shape.V_RR, "visemerr")
        add(Shape.V_AA, "visemeaa", "vopen", "fclmtha", "vrcva")
        add(Shape.V_E, "visemee", "fclmthe", "vlipopen")
        add(Shape.V_I, "visemei", "visemeih", "vwide", "fclmthi")
        add(Shape.V_O, "visemeo", "visemeoh", "fclmtho")
        add(Shape.V_U, "visemeu", "visemeou", "vtighto", "fclmthu")
        // VRM presets.
        add(Shape.V_AA, "aa"); add(Shape.V_I, "ih"); add(Shape.V_U, "ou"); add(Shape.V_E, "ee"); add(Shape.V_O, "oh")
        add(Shape.JOY, "joy", "happy", "fun", "fclalljoy", "fclallfun")
        add(Shape.SORROW, "sorrow", "sad", "fclallsorrow")
        add(Shape.SURPRISED, "surprised", "fclallsurprised")
        add(Shape.ANGRY, "angry", "fclallangry")
    }

    /** Single-letter VRM 0.x visemes are accepted only when the whole name is exactly that letter. */
    private val singleLetters = mapOf("a" to Shape.V_AA, "i" to Shape.V_I, "u" to Shape.V_U, "e" to Shape.V_E, "o" to Shape.V_O)

    fun classify(raw: String): Shape? {
        val n = normalize(raw)
        if (n.isEmpty()) return null
        singleLetters[n]?.let { return it }
        aliases[n]?.let { return it }
        // Common prefixes: "blendShape1.", "BS_", "Face_", "head_", "morph_".
        for (prefix in listOf("blendshape1", "blendshape", "bs", "face", "head", "morph", "shapekey", "ccbase")) {
            if (n.startsWith(prefix) && n.length > prefix.length) aliases[n.removePrefix(prefix)]?.let { return it }
        }
        return null
    }
}

/** Body clip states; clips are chosen by name keywords. */
enum class BodyState(val keywords: List<String>) {
    TALKING(listOf("talk", "speak", "speech", "conversation")),
    LISTENING(listOf("listen", "attentive", "nod")),
    THINKING(listOf("think", "ponder", "thought")),
    HAPPY(listOf("happy", "joy", "laugh", "excite", "cheer")),
    SAD(listOf("sad", "sorrow", "cry", "upset", "disappoint")),
    IDLE(listOf("idle", "breath", "stand", "wait", "rest"));

    companion object {
        /** Clip names that are facial-only (driven procedurally here) and never used as body clips. */
        private val faceOnly = listOf("blink", "smile", "viseme", "mouth", "lipsync", "eye", "look")

        fun from(mood: Mood, speaking: Boolean, listening: Boolean, thinking: Boolean): BodyState = when {
            speaking -> TALKING
            thinking -> THINKING
            listening -> LISTENING
            mood == Mood.HAPPY || mood == Mood.FLIRTY -> HAPPY
            mood == Mood.SAD -> SAD
            mood == Mood.THINKING -> THINKING
            else -> IDLE
        }

        /** Index of the best clip for [state] among [names], falling back to an idle clip, then clip 0. */
        fun pickClip(names: List<String>, state: BodyState): Int? {
            if (names.isEmpty()) return null
            val lower = names.map { it.lowercase() }
            val bodyIdx = lower.indices.filter { i -> faceOnly.none { lower[i].contains(it) } }
            fun find(s: BodyState) = bodyIdx.firstOrNull { i -> s.keywords.any { lower[i].contains(it) } }
            return find(state) ?: find(IDLE) ?: bodyIdx.firstOrNull() ?: 0
        }
    }
}

/** Head/eye offsets in radians produced by the mixer, applied by the 3D rig on top of "look at camera". */
data class HeadPose(val yaw: Float, val pitch: Float, val roll: Float, val breath: Float)

/**
 * Produces smoothed blend-shape weights. [available] = shapes present in the model, used to decide between
 * dedicated viseme targets and ARKit mouth shapes so the mouth isn't driven twice.
 */
class ExpressionMixer(available: Set<Shape>, private val random: Random = Random.Default) {
    private val hasVisemes = available.any { it.isViseme && it != Shape.V_SIL }
    private val hasArkitMouth = Shape.MOUTH_FUNNEL in available || Shape.MOUTH_PUCKER in available
    private val n = Shape.entries.size
    private val current = FloatArray(n)
    private val target = FloatArray(n)

    private var time = 0f
    private var nextBlink = 1.5f + random.nextFloat() * 2f
    private var blinkStart = -10f
    private var doubleBlinkPending = false
    private var gazeX = 0f
    private var gazeY = 0f
    private var gazeTargetX = 0f
    private var gazeTargetY = 0f
    private var nextSaccade = 1f
    private var yaw = 0f
    private var pitch = 0f
    private var roll = 0f

    fun weight(shape: Shape): Float = current[shape.ordinal]

    /** Current eye-closure 0..1 (exposed for tests). */
    var blink = 0f
        private set

    fun update(dt: Float, mood: Mood, lip: LipFrame, speaking: Boolean, listening: Boolean, thinking: Boolean): HeadPose {
        val d = dt.coerceIn(0f, 0.1f)
        time += d
        target.fill(0f)

        val effectiveMood = if (thinking) Mood.THINKING else mood
        applyMood(effectiveMood)
        if (listening) {
            add(Shape.BROW_INNER_UP, 0.18f); add(Shape.EYE_WIDE_L, 0.1f); add(Shape.EYE_WIDE_R, 0.1f)
            add(Shape.SMILE_L, 0.06f); add(Shape.SMILE_R, 0.06f)
        }
        val level = if (speaking) lip.level.coerceIn(0f, 1f) else 0f
        applyMouth(lip.viseme, level)
        updateGaze(d, effectiveMood, speaking)
        updateBlink()

        // Combined shapes for models that only have both-sides / VRM presets.
        set(Shape.SMILE, (target[Shape.SMILE_L.ordinal] + target[Shape.SMILE_R.ordinal]) / 2f)

        // Smooth: mouth fast (follows audio), expressions slow (natural transitions).
        val fast = 1f - exp(-d * 22f)
        val slow = 1f - exp(-d * 4.5f)
        for (i in 0 until n) {
            val s = Shape.entries[i]
            val k = when {
                s == Shape.BLINK || s == Shape.BLINK_L || s == Shape.BLINK_R -> 1f
                s.isViseme || s == Shape.JAW_OPEN || s == Shape.MOUTH_CLOSE || s == Shape.MOUTH_FUNNEL ||
                    s == Shape.MOUTH_PUCKER || s == Shape.MOUTH_ROLL_LOWER || s == Shape.MOUTH_LOWER_DOWN_L ||
                    s == Shape.MOUTH_LOWER_DOWN_R || s == Shape.MOUTH_UPPER_UP_L || s == Shape.MOUTH_UPPER_UP_R ||
                    s == Shape.MOUTH_STRETCH_L || s == Shape.MOUTH_STRETCH_R -> fast
                s.name.startsWith("LOOK_") -> 1f - exp(-d * 14f)
                else -> slow
            }
            current[i] += (target[i].coerceIn(0f, 1f) - current[i]) * k
        }

        // Head motion: gentle idle sway + mood/state offsets + small nods with speech loudness.
        val sway = 0.025f * sin(time * 0.6f * 2f * PI.toFloat() / 3f)
        var ty = sway
        var tp = 0.012f * sin(time * 0.43f) + level * 0.035f
        var tr = 0.015f * sin(time * 0.31f + 1f)
        when (effectiveMood) {
            Mood.THINKING -> { ty += 0.12f; tp -= 0.07f; tr += 0.05f }
            Mood.SAD -> { tp += 0.09f; tr -= 0.03f }
            Mood.FLIRTY -> { tr += 0.09f; ty -= 0.04f }
            Mood.HAPPY -> { tp -= 0.03f }
            Mood.SURPRISED -> { tp -= 0.05f }
            Mood.POUTY -> { ty -= 0.08f; tp += 0.03f }
            Mood.NEUTRAL -> Unit
        }
        if (listening) { tr += 0.07f; tp += 0.02f }
        val hk = 1f - exp(-d * 3f)
        yaw += (ty - yaw) * hk
        pitch += (tp - pitch) * hk
        roll += (tr - roll) * hk
        val breath = sin(time * 2f * PI.toFloat() / 4.2f)
        return HeadPose(yaw, pitch, roll, breath)
    }

    private fun set(s: Shape, v: Float) { target[s.ordinal] = v }
    private fun add(s: Shape, v: Float) { target[s.ordinal] += v }
    private fun both(l: Shape, r: Shape, v: Float) { add(l, v); add(r, v) }

    private fun applyMood(mood: Mood) {
        when (mood) {
            Mood.NEUTRAL -> both(Shape.SMILE_L, Shape.SMILE_R, 0.1f)
            Mood.HAPPY -> {
                both(Shape.SMILE_L, Shape.SMILE_R, 0.7f); both(Shape.CHEEK_SQUINT_L, Shape.CHEEK_SQUINT_R, 0.4f)
                both(Shape.EYE_SQUINT_L, Shape.EYE_SQUINT_R, 0.15f); both(Shape.BROW_OUTER_UP_L, Shape.BROW_OUTER_UP_R, 0.15f)
                add(Shape.JOY, 0.6f)
            }
            Mood.FLIRTY -> {
                add(Shape.SMILE_L, 0.55f); add(Shape.SMILE_R, 0.35f); both(Shape.EYE_SQUINT_L, Shape.EYE_SQUINT_R, 0.3f)
                add(Shape.BROW_OUTER_UP_L, 0.2f); add(Shape.JOY, 0.35f)
            }
            Mood.SAD -> {
                both(Shape.FROWN_L, Shape.FROWN_R, 0.5f); add(Shape.BROW_INNER_UP, 0.6f); add(Shape.MOUTH_SHRUG_UPPER, 0.15f)
                add(Shape.SORROW, 0.6f)
            }
            Mood.SURPRISED -> {
                both(Shape.EYE_WIDE_L, Shape.EYE_WIDE_R, 0.6f); add(Shape.BROW_INNER_UP, 0.5f)
                both(Shape.BROW_OUTER_UP_L, Shape.BROW_OUTER_UP_R, 0.6f); add(Shape.JAW_OPEN, 0.12f); add(Shape.SURPRISED, 0.6f)
            }
            Mood.THINKING -> {
                add(Shape.BROW_DOWN_L, 0.3f); add(Shape.BROW_OUTER_UP_R, 0.3f); both(Shape.MOUTH_PRESS_L, Shape.MOUTH_PRESS_R, 0.2f)
                add(Shape.MOUTH_SHRUG_UPPER, 0.1f)
            }
            Mood.POUTY -> {
                add(Shape.MOUTH_PUCKER, 0.4f); both(Shape.FROWN_L, Shape.FROWN_R, 0.25f)
                both(Shape.BROW_DOWN_L, Shape.BROW_DOWN_R, 0.35f); add(Shape.ANGRY, 0.25f)
            }
        }
    }

    private fun applyMouth(v: Viseme, level: Float) {
        if (level <= 0.001f) return
        if (hasVisemes) {
            val shape = when (v) {
                Viseme.SIL -> return
                Viseme.PP -> Shape.V_PP
                Viseme.FF -> Shape.V_FF
                Viseme.TH -> Shape.V_TH
                Viseme.DD -> Shape.V_DD
                Viseme.KK -> Shape.V_KK
                Viseme.CH -> Shape.V_CH
                Viseme.SS -> Shape.V_SS
                Viseme.NN -> Shape.V_NN
                Viseme.RR -> Shape.V_RR
                Viseme.AA -> Shape.V_AA
                Viseme.E -> Shape.V_E
                Viseme.I -> Shape.V_I
                Viseme.O -> Shape.V_O
                Viseme.U -> Shape.V_U
            }
            add(shape, 0.35f + 0.65f * level)
            // A little jaw on top keeps loud syllables readable on models whose visemes are subtle.
            add(Shape.JAW_OPEN, level * 0.15f)
            return
        }
        if (!hasArkitMouth) {
            // Minimal rig (only jaw / mouthOpen): open with loudness, nearly closed on p/b/m.
            add(Shape.JAW_OPEN, if (v == Viseme.PP) level * 0.1f else level * 0.75f)
            return
        }
        when (v) {
            Viseme.SIL -> Unit
            Viseme.AA -> { add(Shape.JAW_OPEN, 0.7f * level); both(Shape.MOUTH_LOWER_DOWN_L, Shape.MOUTH_LOWER_DOWN_R, 0.2f * level) }
            Viseme.E -> { add(Shape.JAW_OPEN, 0.35f * level); both(Shape.MOUTH_STRETCH_L, Shape.MOUTH_STRETCH_R, 0.4f * level); both(Shape.SMILE_L, Shape.SMILE_R, 0.1f * level) }
            Viseme.I -> { add(Shape.JAW_OPEN, 0.2f * level); both(Shape.MOUTH_STRETCH_L, Shape.MOUTH_STRETCH_R, 0.5f * level); both(Shape.SMILE_L, Shape.SMILE_R, 0.2f * level) }
            Viseme.O -> { add(Shape.JAW_OPEN, 0.45f * level); add(Shape.MOUTH_FUNNEL, 0.6f * level) }
            Viseme.U -> { add(Shape.JAW_OPEN, 0.2f * level); add(Shape.MOUTH_PUCKER, 0.7f * level); add(Shape.MOUTH_FUNNEL, 0.3f * level) }
            Viseme.PP -> { add(Shape.MOUTH_CLOSE, 0.6f * level); both(Shape.MOUTH_PRESS_L, Shape.MOUTH_PRESS_R, 0.4f * level); add(Shape.JAW_OPEN, 0.05f * level) }
            Viseme.FF -> { add(Shape.MOUTH_ROLL_LOWER, 0.5f * level); add(Shape.JAW_OPEN, 0.1f * level); both(Shape.MOUTH_UPPER_UP_L, Shape.MOUTH_UPPER_UP_R, 0.2f * level) }
            Viseme.CH -> { add(Shape.JAW_OPEN, 0.25f * level); add(Shape.MOUTH_FUNNEL, 0.35f * level); add(Shape.MOUTH_PUCKER, 0.2f * level) }
            Viseme.SS -> { add(Shape.JAW_OPEN, 0.15f * level); both(Shape.MOUTH_STRETCH_L, Shape.MOUTH_STRETCH_R, 0.3f * level) }
            Viseme.RR -> { add(Shape.JAW_OPEN, 0.25f * level); add(Shape.MOUTH_PUCKER, 0.25f * level) }
            Viseme.TH, Viseme.DD, Viseme.NN, Viseme.KK -> { add(Shape.JAW_OPEN, 0.3f * level); both(Shape.MOUTH_STRETCH_L, Shape.MOUTH_STRETCH_R, 0.1f * level) }
        }
    }

    private fun updateGaze(d: Float, mood: Mood, speaking: Boolean) {
        // Eyes look at the camera (the user) with small natural saccades; up-and-aside while thinking.
        nextSaccade -= d
        if (nextSaccade <= 0f) {
            nextSaccade = if (speaking) 0.6f + random.nextFloat() * 1.4f else 0.9f + random.nextFloat() * 2.2f
            gazeTargetX = (random.nextFloat() - 0.5f) * 0.16f
            gazeTargetY = (random.nextFloat() - 0.5f) * 0.1f
        }
        var gx = gazeTargetX
        var gy = gazeTargetY
        if (mood == Mood.THINKING) { gx += 0.35f; gy += 0.4f }
        if (mood == Mood.SAD) gy -= 0.2f
        gazeX = gx
        gazeY = gy
        // gx > 0: character looks to her left.
        if (gazeY > 0) both(Shape.LOOK_UP_L, Shape.LOOK_UP_R, gazeY) else both(Shape.LOOK_DOWN_L, Shape.LOOK_DOWN_R, -gazeY)
        if (gazeX > 0) { add(Shape.LOOK_OUT_L, gazeX); add(Shape.LOOK_IN_R, gazeX) } else { add(Shape.LOOK_IN_L, -gazeX); add(Shape.LOOK_OUT_R, -gazeX) }
    }

    private fun updateBlink() {
        if (time >= nextBlink) {
            blinkStart = time
            if (doubleBlinkPending) {
                doubleBlinkPending = false
                nextBlink = time + 2.5f + random.nextFloat() * 3.5f
            } else if (random.nextFloat() < 0.15f) {
                doubleBlinkPending = true
                nextBlink = time + 0.32f
            } else {
                nextBlink = time + 2.5f + random.nextFloat() * 3.5f
            }
        }
        // 70 ms close, 40 ms hold, 130 ms open.
        val t = time - blinkStart
        blink = when {
            t < 0f -> 0f
            t < 0.07f -> t / 0.07f
            t < 0.11f -> 1f
            t < 0.24f -> 1f - (t - 0.11f) / 0.13f
            else -> 0f
        }
        val squint = max(target[Shape.EYE_SQUINT_L.ordinal], target[Shape.EYE_SQUINT_R.ordinal])
        set(Shape.BLINK_L, min(1f, blink + squint * 0.15f))
        set(Shape.BLINK_R, min(1f, blink + squint * 0.15f))
        set(Shape.BLINK, min(1f, blink))
        if (blink > 0.5f) {
            // Eyes don't look around while closed.
            for (s in listOf(Shape.LOOK_UP_L, Shape.LOOK_UP_R, Shape.EYE_WIDE_L, Shape.EYE_WIDE_R)) target[s.ordinal] *= 1f - blink
        }
    }
}
