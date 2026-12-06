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

        /**
         * Turned on in Android's Accessibility settings. It can be on there while [instance] is null:
         * some phones stop the service after the app was closed or updated, and then only switching it
         * off and on again brings it back.
         */
        fun enabledInSettings(context: android.content.Context): Boolean {
            val list = android.provider.Settings.Secure.getString(
                context.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val me = android.content.ComponentName(context, SofiaAccessibilityService::class.java)
            return list.split(':').any { android.content.ComponentName.unflattenFromString(it) == me }
        }

        /** Shows the home screen without phone control. Android allows it only in some cases, so it may do nothing. */
        fun homeWithoutService(context: android.content.Context) = runCatching {
            context.startActivity(
                android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.isSuccess
    }
}
