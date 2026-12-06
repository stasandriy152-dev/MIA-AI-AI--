package com.mia.ai.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mia.ai.MiaApp
import com.mia.ai.ai.InitiativeKind

/** Fires a reminder. Sofia phrases it with the real model if reachable; otherwise a plain reminder is shown. */
class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as MiaApp).container
        val id = inputData.getLong(KEY_ID, -1)
        val reminder = container.reminders.get(id) ?: return Result.success()
        if (reminder.done) return Result.success()
        val s = container.settings.current()
        // Repeating reminders (birthdays, daily pills...) move on to their next time instead of finishing.
        if (!container.reminders.advance(id)) container.reminders.markDone(id)
        if (!s.remindersEnabled) return Result.success()

        val notificationId = (1000 + id % 100000).toInt()
        // The free server may need a minute to wake up: a reminder must not come late because of that.
        val miaText = if (s.isConfigured) kotlinx.coroutines.withTimeoutOrNull(20_000) {
            runCatching { container.brain.generateInitiative(InitiativeKind.REMINDER, reminder.text) }.getOrNull()
        } else null
        if (miaText != null) NotificationHelper.showMiaReminder(applicationContext, notificationId, miaText)
        else NotificationHelper.showPlainReminder(applicationContext, notificationId, reminder.text)
        return Result.success()
    }

    companion object {
        const val KEY_ID = "reminder_id"
        const val TAG = "mia_reminder"
    }
}
