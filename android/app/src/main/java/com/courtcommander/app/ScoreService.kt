package com.courtcommander.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Keeps the scoreboard server answering while the app is in the background.
 * Android freezes a backgrounded app's threads; a phone on the hotspot can then
 * still connect but never gets a reply, and its browser gives up. A foreground
 * service, with its notification, is the supported way to stay awake for this.
 */
class ScoreService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notification(this)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        DisplayServer.start(this)
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "scoreboard"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context) {
            // The server also starts directly, so the score is served even if Android refuses the service.
            DisplayServer.start(context)
            runCatching { context.startForegroundService(Intent(context, ScoreService::class.java)) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScoreService::class.java))
            DisplayServer.stop()
        }

        private fun notification(context: Context): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Scoreboard for other phones", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shown while other phones can open the live score from this one"
                },
            )
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val address = DisplayServer.addresses().firstOrNull()
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle("Showing the score to other phones")
                .setContentText(address?.let { "Open http://$it on the other phone" } ?: "Join this phone's Wi-Fi or hotspot to view")
                .setContentIntent(open)
                .setOngoing(true)
                .build()
        }
    }
}
