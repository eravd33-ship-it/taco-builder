package com.zombieplay.redscreen

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager

/**
 * Knows whether a call is ringing or going on. Several independent signs, and one is enough:
 * the phone's call state, the audio mode (covers calls in WhatsApp and the like), and a call notification.
 */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
class CallWatcher(private val ctx: Context, private val onChange: () -> Unit) {
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val phone = ctx.getSystemService(TelephonyManager::class.java)
    private var modeListener: AudioManager.OnModeChangedListener? = null
    private var callback: TelephonyCallback? = null
    private var oldListener: PhoneStateListener? = null

    @SuppressLint("MissingPermission") // Checked in hasPermission.
    fun start() {
        stop()
        if (Build.VERSION.SDK_INT >= 31) {
            modeListener = AudioManager.OnModeChangedListener { onChange() }
                .also { audio?.addOnModeChangedListener(ctx.mainExecutor, it) }
        }
        if (!hasPermission(ctx)) return
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                callback = CallState { onChange() }.also { phone?.registerTelephonyCallback(ctx.mainExecutor, it) }
            } else {
                oldListener = object : PhoneStateListener() {
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) = onChange()
                }.also { phone?.listen(it, PhoneStateListener.LISTEN_CALL_STATE) }
            }
        } catch (e: Exception) {
            Store(ctx).log("אין מעקב שיחות: ${e.javaClass.simpleName}")
        }
    }

    fun stop() {
        if (Build.VERSION.SDK_INT >= 31) {
            modeListener?.let { audio?.removeOnModeChangedListener(it) }
            callback?.let { phone?.unregisterTelephonyCallback(it) }
        }
        oldListener?.let { phone?.listen(it, PhoneStateListener.LISTEN_NONE) }
        modeListener = null
        callback = null
        oldListener = null
    }

    @android.annotation.TargetApi(31)
    private class CallState(private val changed: () -> Unit) : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) = changed()
    }

    companion object {
        /** How long a call notification counts as ringing, unless the audio mode says the call goes on. */
        const val NOTIFIED_MS = 45_000L

        /**
         * Apps whose call notifications are asked for by name, where asking for all apps does not work.
         * "android" is the system itself, which sends the events about everyone's notifications.
         */
        val CALL_APPS = setOf(
            "android",
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thoughtcrime.securesms", "com.facebook.orca",
            "com.instagram.android", "com.viber.voip", "com.discord", "com.skype.raider", "com.microsoft.teams",
            "us.zoom.videomeetings", "com.google.android.apps.tachyon", "com.google.android.dialer", "com.android.dialer",
            "com.samsung.android.incallui", "com.samsung.android.dialer",
        )

        private var notifiedAt = -1L

        /** The audio mode showed a call the last time it was checked. */
        private var heard = false

        fun hasPermission(ctx: Context) =
            ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

        /** A call notification was posted (WhatsApp and the like). */
        fun callNotified() {
            notifiedAt = SystemClock.elapsedRealtime()
        }

        @SuppressLint("MissingPermission")
        fun isCallActive(ctx: Context): Boolean {
            val mode = ctx.getSystemService(AudioManager::class.java)?.mode ?: AudioManager.MODE_NORMAL
            if (mode > AudioManager.MODE_NORMAL) {
                heard = true
                return true
            }
            if (heard) {
                // The sound of the call is over, so its notification no longer counts as ringing.
                heard = false
                notifiedAt = -1
            }
            if (notifiedAt >= 0 && SystemClock.elapsedRealtime() - notifiedAt < NOTIFIED_MS) return true
            if (!hasPermission(ctx)) return false
            return try {
                ctx.getSystemService(TelecomManager::class.java)?.isInCall == true
            } catch (e: Exception) {
                false
            }
        }
    }
}
