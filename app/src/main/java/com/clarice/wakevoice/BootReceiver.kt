package com.clarice.wakevoice

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == "android.intent.action.QUICKBOOT_POWERON") {
            val svc = Intent(context, WakeWordService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(svc)
                } else {
                    context.startService(svc)
                }
            } catch (_: Throwable) {
                // Android 14/15/16 may restrict starting microphone FGS directly from BOOT_COMPLETED;
                // post a clickable notification so the user can reactivate with one tap.
                postResumeNotification(context)
            }
        }
    }

    private fun postResumeNotification(context: Context) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    WakeWordService.CHANNEL_ID,
                    "Clarice Wake Word",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
                nm.createNotificationChannel(ch)
            }
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("auto_start_wake", true)
            }
            val pending = PendingIntent.getActivity(context, 42, openIntent, PendingIntent.FLAG_IMMUTABLE)
            val notif = NotificationCompat.Builder(context, WakeWordService.CHANNEL_ID)
                .setContentTitle("Clarice Wake Voice")
                .setContentText("Aparelho reiniciado — toque para reativar 'Oi, Clarice'")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            nm.notify(2, notif)
        } catch (_: Throwable) {}
    }
}
