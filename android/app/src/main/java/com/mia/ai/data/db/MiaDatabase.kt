package com.mia.ai.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [ConversationEntity::class, MessageEntity::class, MemoryEntity::class, ReminderEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class MiaDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun memoryDao(): MemoryDao
    abstract fun reminderDao(): ReminderDao

    companion object {
        fun build(context: Context): MiaDatabase =
            Room.databaseBuilder(context, MiaDatabase::class.java, "mia.db").build()
    }
}
