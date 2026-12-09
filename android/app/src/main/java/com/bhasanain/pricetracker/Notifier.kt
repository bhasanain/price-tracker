package com.bhasanain.pricetracker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager

object Notifier {
    private const val CH_REPORT = "report"
    private const val CH_ALARM = "alarm_v1"
    private const val ID_REPORT = 1

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val report = NotificationChannel(CH_REPORT, "Daily price report", NotificationManager.IMPORTANCE_DEFAULT)
        report.description = "What is a good price today and what to buy"
        nm.createNotificationChannel(report)

        val alarm = NotificationChannel(CH_ALARM, "Deal alarm (rings)", NotificationManager.IMPORTANCE_HIGH)
        alarm.description = "Rings like a call when a watched part is at a really good price"
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        alarm.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), attrs)
        alarm.enableVibration(true)
        alarm.vibrationPattern = longArrayOf(0, 800, 600, 800, 600, 800, 600)
        alarm.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        nm.createNotificationChannel(alarm)
    }

    fun report(ctx: Context, title: String, body: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(ctx, CH_REPORT)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title)
            .setContentText(body.lineSequence().firstOrNull() ?: "")
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(ID_REPORT, n)
    }

    /** Rings (sound repeats until you open or dismiss it, or 2 minutes pass) and pops up full screen. */
    fun ring(ctx: Context, p: Part, price: Double, reasons: List<String>, title: String = p.short) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val id = 1000 + (p.name.hashCode() and 0xffff)
        val intent = Intent(ctx, AlarmActivity::class.java).apply {
            putExtra("name", p.name)
            putExtra("title", title)
            putExtra("price", price)
            putExtra("reasons", reasons.joinToString("\n"))
            putExtra("url", p.url)
            putExtra("id", id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pi = PendingIntent.getActivity(
            ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = "SAR ${Logic.money(price)}\n" + reasons.joinToString("\n")
        val n = Notification.Builder(ctx, CH_ALARM)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("BUY ALERT: $title")
            .setContentText("SAR ${Logic.money(price)}")
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setTimeoutAfter(120_000)
            .build()
        n.flags = n.flags or Notification.FLAG_INSISTENT
        nm.notify(id, n)
    }

    fun ringTest(ctx: Context) {
        val fake = Part(
            name = "TEST - Fake deal", url = "https://www.amazon.sa", lastSeen = 0.0, target = null,
            inBuild = false, buying = false, spamDiscount = null, goalPart = false, group = null, bought = null
        )
        ring(ctx, fake, 1234.0, listOf("This is only a test of the ringing alarm."))
    }

    fun cancel(ctx: Context, id: Int) {
        ctx.getSystemService(NotificationManager::class.java).cancel(id)
    }
}
