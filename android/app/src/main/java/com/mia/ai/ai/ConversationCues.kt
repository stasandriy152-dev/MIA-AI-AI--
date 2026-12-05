package com.mia.ai.ai

/**
 * Conversation events that Sofia's 3D body reacts to (greeting wave, nods, thinking pose...).
 *
 * Written by [MiaBrain] from any thread, read by every visible 3D view on the render thread. Each reader
 * keeps the sequence number of the last cue it handled, so the home and voice screens can both react.
 */
sealed interface Cue {
    /** The user sent a message (typed or spoken). */
    data class UserMessage(val text: String) : Cue
    /** The model started generating a reply. */
    data object ReplyStarted : Cue
    /** The reply is complete. */
    data class ReplyDone(val text: String, val mood: Mood) : Cue
    /** Generation failed or was cancelled. */
    data object ReplyEnded : Cue
}

object ConversationCues {
    private const val CAPACITY = 32
    private val ring = arrayOfNulls<Cue>(CAPACITY)
    private var seq = 0L

    @Synchronized
    fun emit(cue: Cue) {
        seq++
        ring[(seq % CAPACITY).toInt()] = cue
    }

    /** Latest sequence number (a new reader starts from here to ignore old cues). */
    @Synchronized
    fun latest(): Long = seq

    /** Cues newer than [after], oldest first; returns the new sequence number to remember. */
    @Synchronized
    fun drain(after: Long, out: MutableList<Cue>): Long {
        val from = maxOf(after + 1, seq - CAPACITY + 1)
        for (s in from..seq) ring[(s % CAPACITY).toInt()]?.let { out += it }
        return seq
    }
}
