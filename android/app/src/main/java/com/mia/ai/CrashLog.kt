package com.mia.ai

import android.content.Context
import android.content.Intent
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the last crash of the app (time, thread, stack trace) in a small file, so a "it suddenly threw me out"
 * can be looked at later: wallpaper settings show it with a share button. Nothing leaves the phone by itself.
 */
object CrashLog {
    private const val FILE = "last_crash.txt"

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, "crash in thread ${thread.name}", error) }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Records a caught error that was survived (e.g. a wallpaper frame), so it can be fixed too. */
    fun caught(context: Context, where: String, error: Throwable) {
        runCatching { write(context.applicationContext, "caught in $where (the app kept running)", error) }
    }

    private fun write(context: Context, what: String, error: Throwable) {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val text = buildString {
            append(time).append("  ").append(what).append('\n')
            append("app ").append(BuildConfig.VERSION_NAME).append(", Android ").append(Build.VERSION.RELEASE)
                .append(", ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("\n\n")
            append(error.stackTraceToString().take(12_000))
        }
        File(context.filesDir, FILE).writeText(text)
    }

    fun last(context: Context): String? = File(context.filesDir, FILE).takeIf { it.exists() }?.readText()

    fun clear(context: Context) { File(context.filesDir, FILE).delete() }

    fun share(context: Context, text: String) {
        runCatching {
            context.startActivity(
                Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
