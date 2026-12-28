package com.ezhou.sttbutton

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context

/**
 * Tells the user that a take's text is waiting on the clipboard, for longer than the bar can. It never holds
 * the dictated words, which would show on the lock screen.
 */
object CopiedNotice {
    private const val CHANNEL = "copied"
    private const val NOTIFICATION_ID = 2
    private const val REQUEST = 2
    private const val STAYS_MS = 10 * 60_000L

    /** [pkg] is the app the text was meant for, when known. [confirmedMissing] is false when it may have been inserted after all. */
    fun post(context: Context, takeId: String, pkg: String?, confirmedMissing: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java)
        // High so that it drops into view over the app being typed in, and silent because the user is looking at the phone.
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.copied_channel), NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            enableVibration(false)
        })
        val open = PendingIntent.getActivity(
            context, REQUEST, MainActivity.intent(context, Tab.TAKES, take = takeId), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val paste = context.getString(R.string.copied_notice_paste)
        manager.notify(NOTIFICATION_ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.red))
            .setContentTitle(context.getString(if (confirmedMissing) R.string.take_copied_not_inserted else R.string.bar_copied_unconfirmed))
            .setContentText(pkg?.let { context.getString(R.string.copied_notice_for, AppNames(context).of(it), paste) } ?: paste)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(STAYS_MS)
            .build())
    }

    fun clear(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
}
