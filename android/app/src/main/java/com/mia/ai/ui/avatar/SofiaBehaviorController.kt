package com.mia.ai.ui.avatar

import com.mia.ai.ai.Cue
import com.mia.ai.ai.Mood
import kotlin.random.Random

/** Logical body animations. Each is looked up in the GLB by exact name first, then by keywords. */
enum class SofiaClip(val exact: String, val keywords: List<String>, val loops: Boolean) {
    IDLE("Idle", listOf("idle", "breath", "stand"), true),
    IDLE_WEIGHT_SHIFT("Idle_WeightShift", listOf("weightshift", "weight"), true),
    IDLE_HANDS_BEHIND("Idle_HandsBehind", listOf("handsbehind", "behindback"), true),
    TALKING("Talking", listOf("talk", "speak"), true),
    LISTENING("Listening", listOf("listen"), true),
    THINKING("Thinking", listOf("think", "ponder"), true),
    WAVE("Wave", listOf("wave", "greet", "hello"), false),
    HEART("Gesture_Heart", listOf("heart"), false),
    HAND_ON_HIP("Gesture_HandOnHip", listOf("hip"), false),
    NOD("Nod", listOf("nod"), false),
    HEAD_TILT("HeadTilt", listOf("tilt"), false),
    LOOK_AROUND("LookAround", listOf("lookaround", "look_around"), false),
    TURN_LEFT("TurnLeft", listOf("turnleft"), false),
    TURN_RIGHT("TurnRight", listOf("turnright"), false),
    SHY("Shy", listOf("shy"), false),
    LAUGH("Laugh", listOf("laugh"), false),
    WALK("Walking", listOf("walk"), true),
    // Used automatically when the model has them (e.g. extra clips from Meshy / Mixamo, see docs).
    ARMS_CROSSED("ArmsCrossed", listOf("armscross", "crossarm", "crossed"), true),
    ADJUST_GLASSES("AdjustGlasses", listOf("glasses"), false),
    SIT("Sitting", listOf("sit"), true);

    companion object {
        /** Maps each logical clip to an index in [names] (null when the model has no such clip). */
        fun resolve(names: List<String>): Map<SofiaClip, Int> {
            val norm = names.map { it.lowercase().filter { c -> c.isLetterOrDigit() || c == '_' } }
            val used = mutableSetOf<Int>()
            val out = mutableMapOf<SofiaClip, Int>()
            // Exact names first so "Idle" is not taken by "Idle_WeightShift" and vice versa.
            for (c in entries) {
                val i = norm.indexOfFirst { it == c.exact.lowercase() }
                if (i >= 0) { out[c] = i; used += i }
            }
            for (c in entries) {
                if (c in out) continue
                val i = norm.indices.firstOrNull { i -> i !in used && c.keywords.any { norm[i].replace("_", "").contains(it.replace("_", "")) } }
                if (i != null) { out[c] = i; used += i }
            }
            return out
        }
    }
}

object GesturePriority {
    const val AMBIENT = 1   // nods, head tilts, looking around
    const val REACTION = 2  // emotional reactions to a reply
    const val GREETING = 3  // waving hello
}

data class GestureRequest(val clip: SofiaClip, val priority: Int, val repeats: Int = 1)

/** What the body should do this frame. */
data class BehaviorDecision(
    val base: SofiaClip,
    val gesture: GestureRequest?,
    /** Mood shown on the face (if the model has a face rig); may differ briefly from the reply mood, e.g. a smile on hello. */
    val faceMood: Mood,
    val thinking: Boolean,
    /** 0..1: how strongly head and neck keep eye contact with the user (camera). */
    val eyeContact: Float,
)

data class BehaviorInput(
    val mood: Mood,
    val speaking: Boolean,
    val listening: Boolean,
    val thinking: Boolean,
    /** Loudness 0..1 of Sofia's own voice right now (from the real audio). */
    val voiceLevel: Float,
)

/**
 * Sofia's behaviour: picks the base animation (idle variants, talking, listening, thinking) and occasional
 * gestures from the conversation, with priorities and cooldowns so only one gesture runs at a time and
 * nothing repeats mechanically. Renderer-independent (unit-tested on the JVM).
 */
class SofiaBehaviorController(
    private val available: Set<SofiaClip>,
    private val random: Random = Random.Default,
    greetOnStart: Boolean = true,
) {
    private var time = 0f
    private var idleVariant = SofiaClip.IDLE
    private var nextIdleSwitch = 25f
    private var nextAmbient = 3f
    private var cueThinking = false
    private var cueThinkingSince = 0f
    private var smileUntil = -1f
    private var pendingGreeting = greetOnStart
    private val lastPlayed = mutableMapOf<SofiaClip, Float>()
    private var wasSpeaking = false
    private var loudFrames = 0

    /**
     * @param cues new conversation cues since the last frame.
     * @param runningPriority priority of the gesture currently playing, or -1 when none.
     */
    fun update(dt: Float, input: BehaviorInput, cues: List<Cue>, runningPriority: Int): BehaviorDecision {
        time += dt.coerceIn(0f, 0.1f)
        var request: GestureRequest? = null
        fun offer(r: GestureRequest?) {
            if (r == null || r.clip !in available) return
            val current = maxOf(runningPriority, request?.priority ?: -1)
            if (r.priority > current) request = r
        }

        if (pendingGreeting && time > 0.6f) {
            pendingGreeting = false
            offer(GestureRequest(SofiaClip.WAVE, GesturePriority.GREETING, repeats = 4))
            smileUntil = time + 3f
        }

        for (cue in cues) when (cue) {
            is Cue.UserMessage -> {
                if (isGreeting(cue.text)) {
                    offer(GestureRequest(SofiaClip.WAVE, GesturePriority.GREETING, repeats = 4))
                    smileUntil = time + 3.5f
                } else if (cooled(SofiaClip.NOD, 2f)) {
                    offer(GestureRequest(SofiaClip.NOD, GesturePriority.AMBIENT))
                }
            }
            Cue.ReplyStarted -> { cueThinking = true; cueThinkingSince = time }
            Cue.ReplyEnded -> cueThinking = false
            is Cue.ReplyDone -> {
                cueThinking = false
                offer(reactionTo(cue.mood, cue.text))
            }
        }
        if (cueThinking && time - cueThinkingSince > 60f) cueThinking = false

        val thinking = input.thinking || (cueThinking && !input.speaking)

        // Speech beats: a short nod on a loud stressed syllable now and then (driven by the real audio).
        if (input.speaking) {
            loudFrames = if (input.voiceLevel > 0.75f) loudFrames + 1 else 0
            if (loudFrames == 3 && cooled(SofiaClip.NOD, 5f) && random.nextFloat() < 0.35f) {
                offer(GestureRequest(SofiaClip.NOD, GesturePriority.AMBIENT))
            }
        }
        if (input.speaking != wasSpeaking) { wasSpeaking = input.speaking; nextAmbient = time + 2f + random.nextFloat() * 2f }

        // Ambient gestures so she never freezes.
        if (time >= nextAmbient) {
            offer(ambient(input, thinking))
            nextAmbient = time + when {
                input.listening -> 2.5f + random.nextFloat() * 3f
                input.speaking -> 3.5f + random.nextFloat() * 4f
                thinking -> 4f + random.nextFloat() * 3f
                else -> 9f + random.nextFloat() * 12f
            }
        }

        // Idle variants change slowly; hands-behind-the-back is the calm default between messages.
        if (time >= nextIdleSwitch) {
            val options = listOf(SofiaClip.IDLE, SofiaClip.IDLE_WEIGHT_SHIFT, SofiaClip.IDLE_HANDS_BEHIND, SofiaClip.ARMS_CROSSED).filter { it in available && it != idleVariant }
            if (options.isNotEmpty()) idleVariant = options[random.nextInt(options.size)]
            nextIdleSwitch = time + 18f + random.nextFloat() * 22f
        }
        if (idleVariant !in available) idleVariant = SofiaClip.IDLE

        val base = when {
            input.speaking -> SofiaClip.TALKING
            thinking -> SofiaClip.THINKING
            input.listening -> SofiaClip.LISTENING
            input.mood == Mood.SAD -> SofiaClip.IDLE_HANDS_BEHIND
            else -> idleVariant
        }.let { if (it in available) it else SofiaClip.IDLE }

        request?.let { lastPlayed[it.clip] = time }
        val faceMood = when {
            time < smileUntil -> Mood.HAPPY
            thinking -> Mood.THINKING
            else -> input.mood
        }
        val eyeContact = when {
            thinking -> 0.25f
            input.speaking || input.listening -> 1f
            else -> 0.85f
        }
        return BehaviorDecision(base, request, faceMood, thinking, eyeContact)
    }

    private fun reactionTo(mood: Mood, text: String): GestureRequest? {
        if (laughs(text) && cooled(SofiaClip.LAUGH, 20f)) return GestureRequest(SofiaClip.LAUGH, GesturePriority.REACTION)
        return when (mood) {
            Mood.HAPPY -> if (cooled(SofiaClip.HEART, 90f) && random.nextFloat() < 0.3f) GestureRequest(SofiaClip.HEART, GesturePriority.REACTION)
                else GestureRequest(SofiaClip.NOD, GesturePriority.AMBIENT)
            Mood.FLIRTY -> if (cooled(SofiaClip.HAND_ON_HIP, 60f) && random.nextFloat() < 0.4f) GestureRequest(SofiaClip.HAND_ON_HIP, GesturePriority.REACTION)
                else GestureRequest(SofiaClip.HEAD_TILT, GesturePriority.AMBIENT)
            Mood.POUTY -> GestureRequest(if (random.nextBoolean()) SofiaClip.TURN_LEFT else SofiaClip.TURN_RIGHT, GesturePriority.REACTION)
            Mood.SAD -> GestureRequest(SofiaClip.SHY, GesturePriority.REACTION)
            Mood.SURPRISED -> GestureRequest(SofiaClip.HEAD_TILT, GesturePriority.REACTION)
            Mood.THINKING -> GestureRequest(SofiaClip.LOOK_AROUND, GesturePriority.AMBIENT)
            Mood.NEUTRAL -> null
        }
    }

    private fun ambient(input: BehaviorInput, thinking: Boolean): GestureRequest? {
        val clip = when {
            input.listening -> if (random.nextFloat() < 0.7f) SofiaClip.NOD else SofiaClip.HEAD_TILT
            input.speaking -> if (random.nextFloat() < 0.6f) SofiaClip.HEAD_TILT else SofiaClip.NOD
            thinking -> if (SofiaClip.ADJUST_GLASSES in available && random.nextFloat() < 0.3f) SofiaClip.ADJUST_GLASSES else SofiaClip.LOOK_AROUND
            else -> when (random.nextInt(10)) {
                in 0..4 -> SofiaClip.LOOK_AROUND
                5 -> SofiaClip.HEAD_TILT
                6 -> if (SofiaClip.ADJUST_GLASSES in available) SofiaClip.ADJUST_GLASSES else SofiaClip.HEAD_TILT
                7 -> SofiaClip.TURN_LEFT
                8 -> SofiaClip.TURN_RIGHT
                else -> if (input.mood == Mood.FLIRTY) SofiaClip.SHY else SofiaClip.HEAD_TILT
            }
        }
        return if (cooled(clip, 4f)) GestureRequest(clip, GesturePriority.AMBIENT) else null
    }

    private fun cooled(clip: SofiaClip, seconds: Float) = time - (lastPlayed[clip] ?: -1000f) >= seconds

    companion object {
        // Plain character classes only: Android's ICU regex rejects some JVM-only flags such as (?U),
        // and \w / \b are ASCII-only on the JVM. Input is lower-cased instead of using IGNORE_CASE.
        private const val NOT_LETTER = "(?![\\p{L}\\p{N}])"
        private val greeting = Regex(
            "^\\s*(привіт\\p{L}*|привет\\p{L}*|вітаю|здрастуй\\p{L}*|здравствуй\\p{L}*|" +
                "добр(ий|ого|ое|ый)\\s+(ранку|ранок|день|дня|вечір|вечора|вечер|утро)|доброго\\s+\\p{L}+|" +
                "hi|hello|hey|hiya|good\\s+(morning|afternoon|evening)|хай|хей|салют|йо)" + NOT_LETTER,
        )
        private val laughter = Regex("(х[аеі]){2,}|ха-ха|хі-хі|lol|haha|😂|🤣|😆|😄")

        fun isGreeting(text: String) = greeting.containsMatchIn(text.trim().take(40).lowercase())
        fun laughs(text: String) = laughter.containsMatchIn(text.take(120).lowercase())
    }
}
