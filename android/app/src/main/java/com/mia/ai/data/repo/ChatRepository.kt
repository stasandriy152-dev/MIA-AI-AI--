package com.mia.ai.data.repo

import com.mia.ai.data.db.ConversationDao
import com.mia.ai.data.db.ConversationEntity
import com.mia.ai.data.db.MessageDao
import com.mia.ai.data.db.MessageEntity
import com.mia.ai.data.db.MessageSearchResult
import com.mia.ai.data.db.Roles
import kotlinx.coroutines.flow.Flow

class ChatRepository(
    private val conversations: ConversationDao,
    private val messages: MessageDao,
) {
    fun observeConversations(): Flow<List<ConversationEntity>> = conversations.observeAll()
    fun observeConversation(id: Long): Flow<ConversationEntity?> = conversations.observe(id)
    fun observeMessages(conversationId: Long): Flow<List<MessageEntity>> = messages.observe(conversationId)

    suspend fun conversation(id: Long): ConversationEntity? = conversations.get(id)

    /** The most recently used conversation, created on first use. */
    suspend fun activeConversationId(): Long = conversations.latest()?.id ?: newConversation()

    suspend fun newConversation(): Long = conversations.insert(ConversationEntity())

    suspend fun addMessage(
        conversationId: Long,
        role: String,
        content: String,
        mood: String? = null,
        source: String,
    ): Long {
        val now = System.currentTimeMillis()
        val id = messages.insert(
            MessageEntity(conversationId = conversationId, role = role, content = content, createdAt = now, mood = mood, source = source)
        )
        val conv = conversations.get(conversationId)
        if (conv != null) {
            val title = if (conv.title.isBlank() && role == Roles.USER) makeTitle(content) else conv.title
            conversations.update(conv.copy(updatedAt = now, title = title))
        }
        return id
    }

    suspend fun messagesAfter(conversationId: Long, afterId: Long) = messages.after(conversationId, afterId)
    suspend fun lastMessages(conversationId: Long, limit: Int) = messages.lastN(conversationId, limit).reversed()
    suspend fun messageCount(conversationId: Long) = messages.count(conversationId)
    suspend fun lastUserMessageTime(): Long? = messages.lastTimeForRole(Roles.USER)
    suspend fun lastTimeForSource(source: String): Long? = messages.lastTimeForSource(source)
    suspend fun recentSummaries(excludeId: Long, limit: Int) = conversations.recentSummarized(excludeId, limit)

    suspend fun updateSummary(conversationId: Long, summary: String, upToId: Long) {
        val conv = conversations.get(conversationId) ?: return
        conversations.update(conv.copy(summary = summary, summarizedUpToId = upToId))
    }

    suspend fun editSummary(conversationId: Long, summary: String) {
        val conv = conversations.get(conversationId) ?: return
        conversations.update(conv.copy(summary = summary.ifBlank { null }))
    }

    suspend fun clearSummary(conversationId: Long) = conversations.clearSummary(conversationId)
    suspend fun clearAllSummaries() = conversations.clearAllSummaries()
    suspend fun search(query: String): List<MessageSearchResult> =
        if (query.isBlank()) emptyList() else messages.search(query.trim())

    suspend fun deleteMessage(id: Long) = messages.delete(id)
    suspend fun deleteConversation(id: Long) = conversations.delete(id)
    suspend fun deleteAllConversations() = conversations.deleteAll()

    private fun makeTitle(text: String): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        return if (clean.length <= 42) clean else clean.take(40).trimEnd() + "…"
    }
}
