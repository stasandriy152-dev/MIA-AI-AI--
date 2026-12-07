package com.mia.ai

import android.app.Application
import com.mia.ai.work.NotificationHelper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MiaApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        com.mia.ai.diag.CrashLog.install(this)
        CrashLog.install(this)
        container = AppContainer(this)
        NotificationHelper.createChannels(this)
        // Make sure scheduled initiatives / reminders reflect current settings (KEEP keeps existing timing).
        container.appScope.launch {
            val settings = container.settings.settings.first()
            container.scheduler.applySettings(settings, reset = false)
            container.reminders.rescheduleAllPending()
        }
    }
}
