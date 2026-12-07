package com.mia.ai.diag

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Why Sofia's app last closed by itself: the last crash kept by [com.mia.ai.CrashLog] plus the reasons Android gives
 * (killed for memory, not responding...), shown in Settings → About with a Copy button: the user has no computer for logcat.
 */
object CrashLog {
    private val TIME = SimpleDateFormat("dd.MM HH:mm:ss", Locale.US)

    /** The last crash, plus the last few reasons Android gives for the app's process ending (Android 11+). */
    fun report(context: Context): String? {
        val parts = mutableListOf<String>()
        runCatching { com.mia.ai.CrashLog.last(context) }.getOrNull()?.let { parts += it.trim() }
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            val am = context.getSystemService(ActivityManager::class.java)
            am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
                .filter { it.reason != ApplicationExitInfo.REASON_USER_REQUESTED && it.reason != ApplicationExitInfo.REASON_USER_STOPPED }
                .forEach { x ->
                    parts += "${TIME.format(Date(x.timestamp))} ${x.processName}: ${reasonName(x.reason)}" +
                        (x.description?.let { " — $it" } ?: "") + " (pss ${x.pss / 1024} MB)"
                }
        }
        return parts.joinToString("\n\n").takeIf { it.isNotBlank() }
    }

    fun clear(context: Context) { runCatching { com.mia.ai.CrashLog.clear(context) } }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too much resource use"
        ApplicationExitInfo.REASON_SIGNALED -> "killed by signal"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission changed"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency died"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization failure"
        ApplicationExitInfo.REASON_EXIT_SELF -> "exited"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> "reason $r"
    }
}
