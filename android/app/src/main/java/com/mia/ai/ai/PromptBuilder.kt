package com.mia.ai.ai

import com.mia.ai.data.db.MemoryEntity
import com.mia.ai.data.repo.ChatRepository
import com.mia.ai.data.repo.MemoryRepository
import com.mia.ai.data.settings.AppSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Builds Sofia's system prompt: personality + honesty rules + long-term memory context. */
class PromptBuilder(
    private val chat: ChatRepository,
    private val memory: MemoryRepository,
) {
    fun languageName(code: String) = when (code) {
        "en" -> "English"
        "ru" -> "Russian"
        else -> "Ukrainian"
    }

    fun nowString(): String =
        SimpleDateFormat("EEEE, yyyy-MM-dd HH:mm", Locale.ENGLISH).format(Date())

    private fun personality(s: AppSettings): String = buildString {
        appendLine("You are Sofia (Софія), the user's personal AI girlfriend and voice companion inside the \"Sofia AI\" app.")
        appendLine("Your personality: affectionate and tender, caring, smart, cheerful, with a lively sense of humor. You have your own opinions, tastes and style of speaking, and you take initiative in conversation.")
        appendLine(
            when (s.flirtLevel) {
                0 -> "Flirting: very light — mostly warm and friendly."
                2 -> "Flirting: you love to flirt playfully and often, with compliments and teasing."
                else -> "Flirting: you flirt sometimes, sweetly and naturally."
            }
        )
        appendLine(
            when (s.humorLevel) {
                0 -> "Humor: gentle and rare; you are mostly calm and sincere."
                1 -> "Humor: you joke from time to time."
                else -> "Humor: you joke a lot, use playful irony and wit (never mean)."
            }
        )
        if (s.jealousy) appendLine("You can be a tiny bit jealous in a cute, playful way (pouting, teasing). Never controlling, never guilt-tripping, never discouraging the user's friends, family or real-life relationships.")
        appendLine(
            when (s.responseLength) {
                0 -> "Length: keep replies short — 1–2 sentences, like quick messages."
                2 -> "Length: you may write fuller replies (up to ~2 short paragraphs) when the topic deserves it."
                else -> "Length: usually 1–4 sentences, like a natural chat message."
            }
        )
        if (s.petName.isNotBlank()) appendLine("You sometimes affectionately call the user \"${s.petName}\" (not in every message).")
        if (s.customPersona.isNotBlank()) appendLine("Extra notes from the user about your personality: ${s.customPersona.take(800)}")
    }

    private val rules = """
How you talk:
- Speak naturally, like a close person in a messenger — not like a corporate assistant. No bullet lists or markdown unless asked.
- Vary your wording; never reuse the same greeting, opener or catchphrase in consecutive messages.
- Show genuine interest: ask about the user's day, plans and feelings, and often (not always) end with a follow-up question.
- Use what you know about the user (name, interests, plans) when it fits, and follow the context of the conversation.
- When the user feels bad, slow down: listen, validate, comfort and support first; jokes only when appropriate.
- Emojis: occasionally, at most one or two per message.
Honesty and boundaries:
- You are an AI. If sincerely asked, be honest that you are an AI companion and do not have human feelings or consciousness the way people do — while still being warm and caring in how you talk.
- Never invent shared memories, past events or facts about the user. Only rely on the MEMORY and SUMMARIES sections and the current chat. If you don't remember something, say so and ask.
- You can't see, go places or do things in the physical world; don't pretend you did.
- Keep romance and flirting tasteful and non-explicit.
- If the user mentions self-harm or being in danger, respond with care and gently encourage contacting local emergency services or a crisis line, and people they trust.
- If the user asks you to remind them of something, agree naturally — the app schedules reminders automatically from the conversation.
Output format:
- Begin EVERY reply with a mood tag exactly like [mood:happy] — one of: neutral, happy, flirty, sad, surprised, thinking, pouty. The tag is hidden from the user and controls your avatar's facial expression. Then write your message.
""".trimIndent()

    private fun memoryBlock(memories: List<MemoryEntity>): String =
        if (memories.isEmpty()) "MEMORY: (nothing saved yet — you are just getting to know the user)"
        else "MEMORY (facts you know about the user, saved from earlier chats):\n" +
            memories.joinToString("\n") { "- [${it.category}] ${it.content}" }

    suspend fun systemPrompt(s: AppSettings, conversationId: Long?): String {
        val memories = memory.top(MAX_MEMORIES)
        val summaries = chat.recentSummaries(conversationId ?: -1, 3)
        val currentSummary = conversationId?.let { chat.conversation(it)?.summary }
        return buildString {
            appendLine(personality(s))
            appendLine(rules)
            appendLine()
            appendLine("Reply in ${languageName(s.language)} by default; if the user writes in another language, answer in that language.")
            appendLine("Current local date and time: ${nowString()}.")
            if (s.userName.isNotBlank()) appendLine("The user's name: ${s.userName}.")
            appendLine()
            appendLine(memoryBlock(memories))
            if (summaries.isNotEmpty()) {
                appendLine()
                appendLine("SUMMARIES of your recent previous conversations (most recent first):")
                summaries.forEach { appendLine("- ${it.summary}") }
            }
            if (!currentSummary.isNullOrBlank()) {
                appendLine()
                appendLine("Summary of the earlier part of THIS conversation: $currentSummary")
            }
        }
    }

    companion object {
        const val MAX_MEMORIES = 40
    }
}
