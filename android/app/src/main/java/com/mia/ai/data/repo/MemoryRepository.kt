package com.mia.ai.data.repo

import com.mia.ai.data.db.MemoryCategory
import com.mia.ai.data.db.MemoryDao
import com.mia.ai.data.db.MemoryEntity
import kotlinx.coroutines.flow.Flow

class MemoryRepository(private val dao: MemoryDao) {
    fun observeAll(): Flow<List<MemoryEntity>> = dao.observeAll()
    fun observeCount(): Flow<Int> = dao.observeCount()
    suspend fun all(): List<MemoryEntity> = dao.all()
    suspend fun top(limit: Int): List<MemoryEntity> = dao.top(limit)

    suspend fun add(category: String, content: String, importance: Int, sourceConversationId: Long? = null, manual: Boolean = false): Long? {
        val text = content.trim()
        if (text.isEmpty()) return null
        // Skip exact duplicates (case-insensitive).
        if (dao.all().any { it.content.equals(text, ignoreCase = true) }) return null
        return dao.insert(
            MemoryEntity(
                category = MemoryCategory.normalize(category),
                content = text.take(500),
                importance = importance.coerceIn(1, 5),
                sourceConversationId = sourceConversationId,
                manual = manual,
            )
        )
    }

    suspend fun update(id: Long, content: String? = null, importance: Int? = null, category: String? = null, manual: Boolean = false) {
        val old = dao.get(id) ?: return
        val newContent = content?.trim()?.take(500)?.ifEmpty { null } ?: old.content
        dao.update(
            old.copy(
                content = newContent,
                importance = (importance ?: old.importance).coerceIn(1, 5),
                category = category?.let { MemoryCategory.normalize(it) } ?: old.category,
                updatedAt = System.currentTimeMillis(),
                manual = old.manual || manual,
            )
        )
    }

    suspend fun delete(id: Long) = dao.deleteById(id)
    suspend fun clear() = dao.deleteAll()
}
