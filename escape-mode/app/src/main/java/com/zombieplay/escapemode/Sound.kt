package com.zombieplay.escapemode

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File

/** Which sound plays with the alert. */
enum class SoundMode { SIREN, RECORDING, FILE, NONE }

object SoundSettings {
    private const val PREFS = "escape_mode"
    private const val KEY_MODE = "sound_mode"
    private const val KEY_FILE_NAME = "sound_file_name"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun recordingFile(ctx: Context) = File(ctx.filesDir, "my_recording.m4a")
    fun pickedFile(ctx: Context) = File(ctx.filesDir, "picked_sound")

    fun mode(ctx: Context): SoundMode {
        val m = runCatching {
            SoundMode.valueOf(prefs(ctx).getString(KEY_MODE, SoundMode.SIREN.name)!!)
        }.getOrDefault(SoundMode.SIREN)
        // If the chosen file is gone, fall back to the siren.
        return when {
            m == SoundMode.RECORDING && !recordingFile(ctx).exists() -> SoundMode.SIREN
            m == SoundMode.FILE && !pickedFile(ctx).exists() -> SoundMode.SIREN
            else -> m
        }
    }

    fun setMode(ctx: Context, mode: SoundMode) {
        prefs(ctx).edit().putString(KEY_MODE, mode.name).apply()
    }

    /** The original name of the file picked from the phone, for showing on screen. */
    fun pickedName(ctx: Context): String = prefs(ctx).getString(KEY_FILE_NAME, null) ?: "קובץ שמע"

    fun setPickedName(ctx: Context, name: String) {
        prefs(ctx).edit().putString(KEY_FILE_NAME, name).apply()
    }

    fun label(ctx: Context, mode: SoundMode = mode(ctx)): String = when (mode) {
        SoundMode.SIREN -> "🚨 סירנה (מובנית)"
        SoundMode.RECORDING -> "🎙 ההקלטה שלי"
        SoundMode.FILE -> "📁 " + pickedName(ctx)
        SoundMode.NONE -> "🔇 בלי צליל (רק רטט)"
    }
}

/**
 * Plays the chosen sound once, at most [MAX_MS] long (a long song is cut off).
 * Uses the alarm volume, so it is heard even when the ringer is on silent.
 */
object SoundPlayer {
    const val MAX_MS = 10_000L
    private const val TAG = "EscapeMode"

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var finishCurrent: (() -> Unit)? = null

    fun play(ctx: Context, mode: SoundMode = SoundSettings.mode(ctx), onDone: () -> Unit = {}) {
        stop()
        if (mode == SoundMode.NONE) {
            onDone()
            return
        }
        val appCtx = ctx.applicationContext
        var done = false
        val finish = {
            if (!done) {
                done = true
                handler.removeCallbacksAndMessages(null)
                player?.let { runCatching { it.stop() }; it.release() }
                player = null
                finishCurrent = null
                onDone()
            }
        }
        try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            when (mode) {
                SoundMode.SIREN -> mp.setDataSource(
                    appCtx, Uri.parse("android.resource://${appCtx.packageName}/${R.raw.escape_siren}")
                )
                SoundMode.RECORDING -> mp.setDataSource(SoundSettings.recordingFile(appCtx).absolutePath)
                SoundMode.FILE -> mp.setDataSource(SoundSettings.pickedFile(appCtx).absolutePath)
                SoundMode.NONE -> Unit
            }
            mp.setOnCompletionListener { finish() }
            mp.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "Sound error $what/$extra")
                finish()
                true
            }
            player = mp
            finishCurrent = finish
            mp.prepare()
            mp.start()
            handler.postDelayed({ finish() }, MAX_MS)
        } catch (e: Exception) {
            Log.w(TAG, "Could not play sound", e)
            finish()
        }
    }

    fun stop() {
        finishCurrent?.invoke()
    }
}
