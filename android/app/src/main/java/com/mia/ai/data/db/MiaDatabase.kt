package com.mia.ai.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ConversationEntity::class, MessageEntity::class, MemoryEntity::class, ReminderEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class MiaDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun memoryDao(): MemoryDao
    abstract fun reminderDao(): ReminderDao

    companion object {
        fun build(context: Context): MiaDatabase =
            Room.databaseBuilder(context, MiaDatabase::class.java, "mia.db").addMigrations(MIGRATION_1_2).build()

        /** v2: repeating reminders (birthdays, every day...). Existing data is kept. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE reminders ADD COLUMN repeatRule TEXT NOT NULL DEFAULT 'none'")
            }
        }
    }
}
