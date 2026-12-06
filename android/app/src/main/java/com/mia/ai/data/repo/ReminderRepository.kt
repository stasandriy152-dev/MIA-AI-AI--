package com.mia.ai.data.repo

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.mia.ai.data.db.ReminderDao
import com.mia.ai.data.db.ReminderEntity
import com.mia.ai.data.db.ReminderRepeat
import com.mia.ai.work.ReminderWorker
import kotlinx.coroutines.flow.Flow
import java.util.concurrent.TimeUnit

class ReminderRepository(context: Context, private val dao: ReminderDao) {
    private val workManager = WorkManager.getInstance(context)

    fun observeAll(): Flow<List<ReminderEntity>> = dao.observeAll()
    suspend fun get(id: Long) = dao.get(id)

    suspend fun pending(): List<ReminderEntity> = dao.pending()

    suspend fun add(text: String, triggerAt: Long, createdByMia: Boolean, repeatRule: String = ReminderRepeat.NONE): Long? {
        val clean = text.trim()
        if (clean.isEmpty() || triggerAt <= System.currentTimeMillis()) return null
        // Avoid duplicates of the same reminder at the same minute.
        if (dao.pending().any { it.text.equals(clean, true) && kotlin.math.abs(it.triggerAt - triggerAt) < 60_000 }) return null
        val id = dao.insert(ReminderEntity(text = clean.take(300), triggerAt = triggerAt, createdByMia = createdByMia, repeatRule = ReminderRepeat.normalize(repeatRule)))
        schedule(id, triggerAt)
        return id
    }

    suspend fun markDone(id: Long) {
        dao.get(id)?.let { dao.update(it.copy(done = true)) }
    }

    /** After a repeating reminder fired: moves it to its next time. Returns false if it doesn't repeat. */
    suspend fun advance(id: Long): Boolean {
        val r = dao.get(id) ?: return false
        val next = ReminderRepeat.next(r.repeatRule, r.triggerAt) ?: return false
        dao.update(r.copy(triggerAt = next, done = false))
        schedule(id, next)
        return true
    }

    suspend fun delete(id: Long) {
        workManager.cancelUniqueWork(workName(id))
        dao.delete(id)
    }

    suspend fun deleteAll() {
        cancelAllScheduled()
        dao.deleteAll()
    }

    suspend fun rescheduleAllPending() {
        val now = System.currentTimeMillis()
        dao.pending().forEach { r ->
            if (r.triggerAt > now - TimeUnit.HOURS.toMillis(12)) schedule(r.id, r.triggerAt, ExistingWorkPolicy.KEEP)
        }
    }

    suspend fun cancelAllScheduled() {
        dao.pending().forEach { workManager.cancelUniqueWork(workName(it.id)) }
    }

    private fun schedule(id: Long, triggerAt: Long, policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE) {
        val delay = (triggerAt - System.currentTimeMillis()).coerceAtLeast(0)
        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(ReminderWorker.KEY_ID to id))
            .addTag(ReminderWorker.TAG)
            .build()
        workManager.enqueueUniqueWork(workName(id), policy, request)
    }

    private fun workName(id: Long) = "mia_reminder_$id"
}
