package com.mia.ai.work

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mia.ai.MiaApp
import com.mia.ai.ai.InitiativeKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Runs one of Sofia's initiatives. The text always comes from a real model call; if the model can't be
 * reached nothing is shown (no fake "AI" messages).
 */
class InitiativeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as MiaApp).container
        val kind = runCatching { InitiativeKind.valueOf(inputData.getString(KEY_KIND).orEmpty()) }.getOrNull()
            ?: return Result.failure()
        val s = container.settings.current()
        if (!s.isConfigured) return Result.success()

        val enabled = when (kind) {
            InitiativeKind.MORNING -> s.morningEnabled
            InitiativeKind.NIGHT -> s.nightEnabled
            InitiativeKind.CHECK_IN -> s.checkInEnabled
            InitiativeKind.REMINDER -> false
        }
        if (!enabled) return Result.success()

        val cal = Calendar.getInstance()
        val nowMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)

        // Periodic work can be delayed by Doze; don't say "good morning" in the afternoon.
        val target = inputData.getInt(KEY_TARGET_MINUTES, -1)
        if (target >= 0) {
            val diff = abs(nowMinutes - target).let { minOf(it, 1440 - it) }
            if (diff > 120) return Result.success()
        }

        if (kind == InitiativeKind.CHECK_IN) {
            if (s.isQuietTime(nowMinutes)) return Result.success()
            val now = System.currentTimeMillis()
            val lastUser = container.chat.lastUserMessageTime() ?: 0L
            val lastInitiative = container.chat.lastTimeForSource(com.mia.ai.data.db.Sources.INITIATIVE) ?: 0L
            // The user talked recently, or Sofia already reached out and got no answer: stay quiet.
            if (now - lastUser < TimeUnit.HOURS.toMillis(2)) return Result.success()
            if (lastInitiative > lastUser) return Result.success()
        }

        val inForeground = withContext(Dispatchers.Main) {
            ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        if (kind == InitiativeKind.CHECK_IN && inForeground) return Result.success()

        // Good morning comes with a short briefing: weather, alarm, today's reminders and dates.
        val facts = if (kind == InitiativeKind.MORNING) runCatching { container.skills.briefingFacts() }.getOrNull() else null
        val text = container.brain.generateInitiative(kind, extraFacts = facts)
            ?: return if (runAttemptCount < 2) Result.retry() else Result.success()

        if (!inForeground) NotificationHelper.showMiaMessage(applicationContext, kind.ordinal + 100, text)
        return Result.success()
    }

    companion object {
        const val KEY_KIND = "kind"
        const val KEY_TARGET_MINUTES = "target_minutes"
    }
}
