package com.zombieplay.escapemode

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** The vibration and the notification. */
object Alarm {
    // v2: the channel no longer has a sound of its own; the app plays the chosen sound itself.
    private const val CHANNEL_ID = "escape_alerts_v2"
    private const val OLD_CHANNEL_ID = "escape_alerts"

    // Long-short-long "run!" pattern (milliseconds: wait, vibrate, pause, vibrate...)
    private val PATTERN = longArrayOf(0, 700, 200, 700, 200, 1200)

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel(OLD_CHANNEL_ID)
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            ctx.getString(R.string.channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = ctx.getString(R.string.channel_desc)
            enableVibration(true)
            vibrationPattern = PATTERN
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    /** Vibrates and notifies for each place, then plays the sound once. [onDone] runs when the sound ends. */
    fun fire(ctx: Context, placeNames: Map<Int, String>, onDone: () -> Unit = {}) {
        ensureChannel(ctx)
        vibrate(ctx)
        placeNames.forEach { (id, name) -> notify(ctx, name, id) }
        SoundPlayer.play(ctx, onDone = onDone)
    }

    fun fire(ctx: Context, placeName: String, notificationId: Int, onDone: () -> Unit = {}) =
        fire(ctx, mapOf(notificationId to placeName), onDone)

    private fun vibrate(ctx: Context) {
        val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ctx.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Vibrator::class.java)
        }
        if (!vibrator.hasVibrator()) return
        // "Alarm" usage so Android does not drop the vibration while the app is in the background.
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        @Suppress("DEPRECATION")
        vibrator.vibrate(VibrationEffect.createWaveform(PATTERN, -1), attrs)
    }

    private fun notify(ctx: Context, placeName: String, notificationId: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return

        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(ctx.getString(R.string.alert_title))
            .setContentText("אזור: $placeName")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVibrate(PATTERN)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        NotificationManagerCompat.from(ctx).notify(notificationId, notification)
    }
}
