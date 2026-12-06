package com.mia.ai.voice.live

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mia.ai.MainActivity
import com.mia.ai.MiaApp
import com.mia.ai.R

/**
 * Keeps the live voice call running while the user is in another app (so Sofia can open and close apps
 * by voice). Android requires a visible notification for this; it has an "End" button. The service
 * runs only during a call and stops when the call ends.
 */
class LiveCallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_END) {
            (application as MiaApp).container.live.stop()
            stopSafely()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.live_call_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val end = PendingIntent.getService(
            this, 2, Intent(this, LiveCallService::class.java).setAction(ACTION_END),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.mia_name))
            .setContentText(getString(R.string.live_call_notification))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.live_end_call), end)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .build()
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.isSuccess
        startPending = false
        // The call already ended (e.g. no internet) before Android got here: stop only now that the
        // notification is up. Stopping earlier makes Android close the whole app.
        if (!ok || stopRequested || !(application as MiaApp).container.live.state.value.inCall) {
            stopRequested = false
            stopSafely()
        }
        return START_NOT_STICKY
    }

    private fun stopSafely() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    companion object {
        private const val CHANNEL = "sofia_live_call"
        private const val NOTIFICATION_ID = 4711
        private const val ACTION_END = "com.mia.ai.END_LIVE_CALL"

        /** A start was asked but Android has not run onStartCommand yet. */
        @Volatile private var startPending = false
        @Volatile private var stopRequested = false

        fun start(context: Context) {
            // Android needs RECORD_AUDIO for a microphone service; without it starting would close the app.
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) return
            stopRequested = false
            startPending = runCatching { ContextCompat.startForegroundService(context, Intent(context, LiveCallService::class.java)) }.isSuccess
        }

        fun stop(context: Context) {
            // Stopping before the service showed its notification crashes the app: let it stop itself then.
            if (startPending) { stopRequested = true; return }
            runCatching { context.stopService(Intent(context, LiveCallService::class.java)) }
        }
    }
}
