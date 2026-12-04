package com.mia.ai.ai

/** Emotional state shown on the avatar. The model picks one per reply via a hidden tag. */
enum class Mood(val tag: String) {
    NEUTRAL("neutral"),
    HAPPY("happy"),
    FLIRTY("flirty"),
    SAD("sad"),
    SURPRISED("surprised"),
    THINKING("thinking"),
    POUTY("pouty");

    companion object {
        fun fromTag(tag: String?): Mood = entries.firstOrNull { it.tag == tag?.lowercase()?.trim() } ?: NEUTRAL
    }
}

/** Splits the leading `[mood:xxx]` tag from the reply, also while the reply is still streaming. */
object MoodParser {
    private val regex = Regex("^\\s*\\[mood:\\s*([a-zA-Z]+)\\s*]\\s*")

    data class Parsed(val mood: Mood?, val text: String, val pending: Boolean)

    fun parse(raw: String): Parsed {
        val m = regex.find(raw)
        if (m != null) return Parsed(Mood.fromTag(m.groupValues[1]), raw.substring(m.range.last + 1), false)
        val trimmed = raw.trimStart()
        // Tag may still be arriving: hide the partial "[mood:..." for a moment.
        if (trimmed.isNotEmpty() && "[mood:".startsWith(trimmed.take(6)) && !trimmed.contains(']') && trimmed.length < 24) {
            return Parsed(null, "", true)
        }
        // Defensive: remove a tag the model placed elsewhere.
        return Parsed(null, raw.replace(Regex("\\[mood:\\s*[a-zA-Z]+\\s*]\\s*"), ""), false)
    }
}
