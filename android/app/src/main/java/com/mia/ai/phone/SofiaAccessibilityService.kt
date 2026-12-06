package com.mia.ai.phone

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Optional "phone control" for Sofia, turned on by the user in Android's Accessibility settings.
 * Used only to go home / back / show recent apps and to open apps while Sofia runs in the background.
 * It does not read what is on the screen.
 */
class SofiaAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // Android brings phone control back after it closed Sofia or after a restart: bring her ears back too.
        com.mia.ai.assistant.WakeWordService.startIfEnabled(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    companion object {
        @Volatile var instance: SofiaAccessibilityService? = null
            private set

        val isEnabled: Boolean get() = instance != null
    }
}
