package com.mia.ai.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** Short AI-written summary of the dialogue (everything up to [summarizedUpToId]). */
    val summary: String? = null,
    val summarizedUpToId: Long = 0,
)

object Roles {
    const val USER = "user"
    const val ASSISTANT = "assistant"
}

object Sources {
    const val CHAT = "chat"
    const val VOICE = "voice"
    const val INITIATIVE = "initiative"
    const val REMINDER = "reminder"
}

@Entity(
    tableName = "messages",
    foreignKeys = [ForeignKey(
        entity = ConversationEntity::class,
        parentColumns = ["id"],
        childColumns = ["conversationId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("conversationId")],
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val role: String,
    val content: String,
    val createdAt: Long = System.currentTimeMillis(),
    val mood: String? = null,
    val source: String = Sources.CHAT,
)

object MemoryCategory {
    const val NAME = "name"
    const val INTEREST = "interest"
    const val PREFERENCE = "preference"
    const val FACT = "fact"
    const val PLAN = "plan"
    const val AGREEMENT = "agreement"
    const val PERSON = "person"
    val all = listOf(NAME, INTEREST, PREFERENCE, FACT, PLAN, AGREEMENT, PERSON)
    fun normalize(raw: String?): String = all.firstOrNull { it == raw?.lowercase()?.trim() } ?: FACT
}

@Entity(tableName = "memories")
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val category: String,
    val content: String,
    /** 1 (minor) .. 5 (very important). */
    val importance: Int = 3,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "source_conversation_id") val sourceConversationId: Long? = null,
    /** true if the user added/edited it by hand. */
    val manual: Boolean = false,
)

@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val triggerAt: Long,
    val createdAt: Long = System.currentTimeMillis(),
    val done: Boolean = false,
    val createdByMia: Boolean = false,
    /** How the reminder repeats: [ReminderRepeat.NONE], DAILY, WEEKLY, MONTHLY or YEARLY (birthdays). */
    val repeatRule: String = ReminderRepeat.NONE,
)

object ReminderRepeat {
    const val NONE = "none"
    const val DAILY = "daily"
    const val WEEKLY = "weekly"
    const val MONTHLY = "monthly"
    const val YEARLY = "yearly"
    val all = listOf(NONE, DAILY, WEEKLY, MONTHLY, YEARLY)
    fun normalize(raw: String?): String = all.firstOrNull { it == raw?.lowercase()?.trim() } ?: NONE

    /** Next time after [from] (epoch ms, local time zone), or null when the reminder doesn't repeat. */
    fun next(rule: String, from: Long, now: Long = System.currentTimeMillis()): Long? {
        if (normalize(rule) == NONE) return null
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = from }
        var guard = 0
        do {
            when (normalize(rule)) {
                DAILY -> cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
                WEEKLY -> cal.add(java.util.Calendar.WEEK_OF_YEAR, 1)
                MONTHLY -> cal.add(java.util.Calendar.MONTH, 1)
                else -> cal.add(java.util.Calendar.YEAR, 1)
            }
        } while (cal.timeInMillis <= now && ++guard < 4000)
        return cal.timeInMillis
    }
}

/** Search hit for the history screen. */
data class MessageSearchResult(
    val messageId: Long,
    val conversationId: Long,
    val role: String,
    val content: String,
    val createdAt: Long,
    val conversationTitle: String,
)
