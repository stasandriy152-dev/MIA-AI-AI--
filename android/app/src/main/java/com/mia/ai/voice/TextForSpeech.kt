package com.mia.ai.voice

/** Cleans chat text before it is spoken: removes emoji, markdown symbols and URLs. */
object TextForSpeech {
    private val emoji = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}\\x{2B00}-\\x{2BFF}\\x{1F1E6}-\\x{1F1FF}]")
    private val url = Regex("https?://\\S+")
    private val markdown = Regex("[*_`#>~|]+")
    private val moodTag = Regex("\\[mood:\\s*[a-zA-Z]+\\s*]")

    fun clean(text: String): String = text
        .replace(moodTag, "")
        .replace(url, "")
        .replace(emoji, "")
        .replace(markdown, "")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** Splits long text on sentence boundaries into chunks no longer than [max]. */
    fun chunks(text: String, max: Int): List<String> {
        if (text.length <= max) return listOf(text)
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        text.split(Regex("(?<=[.!?…])\\s+")).forEach { sentence ->
            if (sb.length + sentence.length + 1 > max && sb.isNotEmpty()) { out += sb.toString(); sb.clear() }
            if (sentence.length > max) sentence.chunked(max).forEach { out += it } else sb.append(sentence).append(' ')
        }
        if (sb.isNotBlank()) out += sb.toString().trim()
        return out
    }
}
