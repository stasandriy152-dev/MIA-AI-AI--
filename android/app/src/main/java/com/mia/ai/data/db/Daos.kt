package com.mia.ai.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Insert suspend fun insert(c: ConversationEntity): Long
    @Update suspend fun update(c: ConversationEntity)
    @Query("SELECT * FROM conversations WHERE id = :id") suspend fun get(id: Long): ConversationEntity?
    @Query("SELECT * FROM conversations WHERE id = :id") fun observe(id: Long): Flow<ConversationEntity?>
    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC LIMIT 1") suspend fun latest(): ConversationEntity?
    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC") fun observeAll(): Flow<List<ConversationEntity>>
    @Query("SELECT * FROM conversations WHERE summary IS NOT NULL AND id != :excludeId ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun recentSummarized(excludeId: Long, limit: Int): List<ConversationEntity>
    @Query("UPDATE conversations SET updatedAt = :time WHERE id = :id") suspend fun touch(id: Long, time: Long)
    @Query("UPDATE conversations SET summary = NULL, summarizedUpToId = 0 WHERE id = :id") suspend fun clearSummary(id: Long)
    @Query("UPDATE conversations SET summary = NULL, summarizedUpToId = 0") suspend fun clearAllSummaries()
    @Query("DELETE FROM conversations WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM conversations") suspend fun deleteAll()
}

@Dao
interface MessageDao {
    @Insert suspend fun insert(m: MessageEntity): Long
    @Query("SELECT * FROM messages WHERE conversationId = :cid ORDER BY id ASC") fun observe(cid: Long): Flow<List<MessageEntity>>
    @Query("SELECT * FROM messages WHERE conversationId = :cid AND id > :afterId ORDER BY id ASC")
    suspend fun after(cid: Long, afterId: Long): List<MessageEntity>
    @Query("SELECT * FROM messages WHERE conversationId = :cid ORDER BY id DESC LIMIT :limit")
    suspend fun lastN(cid: Long, limit: Int): List<MessageEntity>
    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :cid") suspend fun count(cid: Long): Int
    @Query("SELECT MAX(createdAt) FROM messages WHERE role = :role") suspend fun lastTimeForRole(role: String): Long?
    @Query("SELECT MAX(createdAt) FROM messages WHERE source = :source") suspend fun lastTimeForSource(source: String): Long?
    @Query(
        """SELECT m.id AS messageId, m.conversationId AS conversationId, m.role AS role, m.content AS content,
           m.createdAt AS createdAt, c.title AS conversationTitle
           FROM messages m JOIN conversations c ON c.id = m.conversationId
           WHERE m.content LIKE '%' || :query || '%' ORDER BY m.createdAt DESC LIMIT 200"""
    )
    suspend fun search(query: String): List<MessageSearchResult>
    @Query("DELETE FROM messages WHERE id = :id") suspend fun delete(id: Long)
}

@Dao
interface MemoryDao {
    @Insert suspend fun insert(m: MemoryEntity): Long
    @Update suspend fun update(m: MemoryEntity)
    @Delete suspend fun delete(m: MemoryEntity)
    @Query("DELETE FROM memories WHERE id = :id") suspend fun deleteById(id: Long)
    @Query("SELECT * FROM memories WHERE id = :id") suspend fun get(id: Long): MemoryEntity?
    @Query("SELECT * FROM memories ORDER BY importance DESC, updatedAt DESC") fun observeAll(): Flow<List<MemoryEntity>>
    @Query("SELECT * FROM memories ORDER BY importance DESC, updatedAt DESC LIMIT :limit") suspend fun top(limit: Int): List<MemoryEntity>
    @Query("SELECT * FROM memories ORDER BY id ASC") suspend fun all(): List<MemoryEntity>
    @Query("SELECT COUNT(*) FROM memories") fun observeCount(): Flow<Int>
    @Query("DELETE FROM memories") suspend fun deleteAll()
}

@Dao
interface ReminderDao {
    @Insert suspend fun insert(r: ReminderEntity): Long
    @Update suspend fun update(r: ReminderEntity)
    @Query("SELECT * FROM reminders WHERE id = :id") suspend fun get(id: Long): ReminderEntity?
    @Query("SELECT * FROM reminders ORDER BY done ASC, triggerAt ASC") fun observeAll(): Flow<List<ReminderEntity>>
    @Query("SELECT * FROM reminders WHERE done = 0 ORDER BY triggerAt ASC") suspend fun pending(): List<ReminderEntity>
    @Query("DELETE FROM reminders WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM reminders") suspend fun deleteAll()
}
