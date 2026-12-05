package com.mia.ai.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.mia.ai.ai.InitiativeKind
import com.mia.ai.data.settings.AppSettings
import java.util.Calendar
import java.util.concurrent.TimeUnit

/** Schedules Sofia's voluntary initiatives (morning greeting, good night, check-ins). All optional. */
class InitiativeScheduler(context: Context) {
    private val wm = WorkManager.getInstance(context)

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /**
     * @param reset true when the user changed the schedule (re-computes timing),
     *              false on app start (keeps already scheduled work).
     */
    fun applySettings(s: AppSettings, reset: Boolean) {
        val policy = if (reset) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP
        val active = s.isConfigured
        if (active && s.morningEnabled) daily(InitiativeKind.MORNING, s.morningMinutes, policy) else wm.cancelUniqueWork(name(InitiativeKind.MORNING))
        if (active && s.nightEnabled) daily(InitiativeKind.NIGHT, s.nightMinutes, policy) else wm.cancelUniqueWork(name(InitiativeKind.NIGHT))
        if (active && s.checkInEnabled) checkIn(s.checkInHours, policy) else wm.cancelUniqueWork(name(InitiativeKind.CHECK_IN))
    }

    fun cancelAll() {
        InitiativeKind.entries.forEach { wm.cancelUniqueWork(name(it)) }
    }

    private fun daily(kind: InitiativeKind, minutesOfDay: Int, policy: ExistingPeriodicWorkPolicy) {
        val request = PeriodicWorkRequestBuilder<InitiativeWorker>(24, TimeUnit.HOURS, 30, TimeUnit.MINUTES)
            .setInitialDelay(delayUntil(minutesOfDay), TimeUnit.MILLISECONDS)
            .setConstraints(network)
            .setInputData(workDataOf(InitiativeWorker.KEY_KIND to kind.name, InitiativeWorker.KEY_TARGET_MINUTES to minutesOfDay))
            .addTag(TAG)
            .build()
        wm.enqueueUniquePeriodicWork(name(kind), policy, request)
    }

    private fun checkIn(hours: Int, policy: ExistingPeriodicWorkPolicy) {
        val h = hours.coerceIn(1, 24).toLong()
        val request = PeriodicWorkRequestBuilder<InitiativeWorker>(h, TimeUnit.HOURS, 20, TimeUnit.MINUTES)
            .setInitialDelay(h, TimeUnit.HOURS)
            .setConstraints(network)
            .setInputData(workDataOf(InitiativeWorker.KEY_KIND to InitiativeKind.CHECK_IN.name))
            .addTag(TAG)
            .build()
        wm.enqueueUniquePeriodicWork(name(InitiativeKind.CHECK_IN), policy, request)
    }

    private fun name(kind: InitiativeKind) = "mia_initiative_${kind.name.lowercase()}"

    companion object {
        const val TAG = "mia_initiative"

        /** Delay from now until the next occurrence of [minutesOfDay]. */
        fun delayUntil(minutesOfDay: Int, now: Calendar = Calendar.getInstance()): Long {
            val target = (now.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, minutesOfDay / 60)
                set(Calendar.MINUTE, minutesOfDay % 60)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (!after(now)) add(Calendar.DAY_OF_YEAR, 1)
            }
            return target.timeInMillis - now.timeInMillis
        }
    }
}
