package com.ezhou.sttbutton

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Holds the microphone foreground state for the length of a take. Android only lets an app capture
 * audio from the background while one of these is running, and it keeps the process, with the
 * models loaded in it, ahead of cached apps for low-memory kills.
 */
class RecordingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.recording_channel), NotificationManager.IMPORTANCE_LOW))
        val notification = recordingNotification(this, intent?.getLongExtra(EXTRA_RECORDED_MS, 0) ?: 0)
        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 1
        private const val EXTRA_RECORDED_MS = "recorded_ms"

        fun recording(context: Context, recordedMs: Long) =
            Intent(context, RecordingService::class.java).putExtra(EXTRA_RECORDED_MS, recordedMs)

        fun showRecording(context: Context, recordedMs: Long) = update(context, recordingNotification(context, recordedMs))

        fun showWriting(context: Context) = update(context, builder(context).setContentTitle(context.getString(R.string.bar_writing)).setShowWhen(false).build())

        /** The cancel is for a notification posted while Android refused to run the service, which nothing else would remove. */
        fun stop(context: Context) {
            context.stopService(Intent(context, RecordingService::class.java))
            context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        }

        private fun update(context: Context, notification: Notification) =
            context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)

        /** The system counts the seconds, so a take posts nothing while it runs. */
        private fun recordingNotification(context: Context, recordedMs: Long): Notification = builder(context)
            .setContentTitle(context.getString(R.string.bar_recording))
            .setWhen(System.currentTimeMillis() - recordedMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .build()

        private fun builder(context: Context) = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.red))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(PendingIntent.getActivity(context, 0, MainActivity.intent(context, Tab.TAKES), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }
}
