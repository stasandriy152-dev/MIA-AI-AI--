package com.mia.ai.ai

import com.mia.ai.data.db.Roles
import com.mia.ai.data.repo.ChatRepository

/** Keeps short rolling summaries of dialogues so Sofia remembers the gist of long/old chats. */
class Summarizer(private val llm: LlmClient, private val chat: ChatRepository) {

    /**
     * Summarizes everything except the last [keepRecent] messages once enough unsummarized
     * messages have accumulated ([threshold]). Use threshold small when closing a conversation.
     */
    suspend fun summarizeIfNeeded(conversationId: Long, languageName: String, threshold: Int = 24, keepRecent: Int = 10): Boolean {
        val conv = chat.conversation(conversationId) ?: return false
        val pending = chat.messagesAfter(conversationId, conv.summarizedUpToId)
        if (pending.size < threshold) return false
        val toSummarize = if (keepRecent > 0) pending.dropLast(keepRecent) else pending
        if (toSummarize.isEmpty()) return false

        val dialogue = toSummarize.joinToString("\n") {
            (if (it.role == Roles.USER) "User: " else "Sofia: ") + it.content.take(1200)
        }
        val prompt = buildString {
            if (!conv.summary.isNullOrBlank()) appendLine("Previous summary: ${conv.summary}\n")
            appendLine("New part of the conversation:")
            append(dialogue)
        }
        val summary = llm.complete(
            listOf(
                ChatMessageDto(
                    "system",
                    "Summarize the conversation between the user and Sofia (an AI companion) in $languageName in 2–5 short sentences. " +
                        "Merge with the previous summary if given. Keep concrete facts: topics, events in the user's life, plans, promises, emotions. " +
                        "Write in the third person (\"The user...\"). No preamble, output only the summary."
                ),
                ChatMessageDto("user", prompt),
            ),
            temperature = 0.2f, maxTokens = 350,
        )
        chat.updateSummary(conversationId, summary.trim().take(1500), toSummarize.last().id)
        return true
    }
}
