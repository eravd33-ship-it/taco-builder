package com.zombieplay.escapemode

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.UUID

/** A saved voice: someone's recording or an audio file (for example a WhatsApp voice message). */
data class Voice(val id: String, val name: String)

/** The list of saved voices. The audio files live in the app's private folder. */
object VoiceLibrary {
    private const val PREFS = "escape_mode"
    private const val KEY_VOICES = "voices"
    const val MAX_BYTES = 30L * 1024 * 1024

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun dir(ctx: Context) = File(ctx.filesDir, "voices").apply { mkdirs() }
    fun file(ctx: Context, id: String) = File(dir(ctx), id)

    fun list(ctx: Context): List<Voice> {
        migrateOldSounds(ctx)
        val raw = prefs(ctx).getString(KEY_VOICES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getJSONObject(it) }
                .map { Voice(it.getString("id"), it.getString("name")) }
                .filter { file(ctx, it.id).exists() }
        }.getOrDefault(emptyList())
    }

    fun find(ctx: Context, id: String) = list(ctx).firstOrNull { it.id == id }

    private fun save(ctx: Context, voices: List<Voice>) {
        val arr = JSONArray()
        voices.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name)) }
        prefs(ctx).edit().putString(KEY_VOICES, arr.toString()).apply()
    }

    /** Copies the audio in and adds it to the list. Throws if it is too big or unreadable. */
    fun add(ctx: Context, name: String, input: InputStream): Voice {
        val voice = Voice(UUID.randomUUID().toString(), name)
        val target = file(ctx, voice.id)
        try {
            input.use { inp ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) throw TooBigException()
                        out.write(buf, 0, n)
                    }
                }
            }
        } catch (e: Exception) {
            target.delete()
            throw e
        }
        save(ctx, list(ctx) + voice)
        return voice
    }

    fun remove(ctx: Context, id: String) {
        file(ctx, id).delete()
        save(ctx, list(ctx).filterNot { it.id == id })
    }

    class TooBigException : Exception("too big")

    /** Version 1.1 kept a single recording and a single picked file; move them into the list. */
    private fun migrateOldSounds(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean("voices_migrated", false)) return
        p.edit().putBoolean("voices_migrated", true).apply()
        val oldMode = p.getString("sound_mode", null)
        val olds = listOf(
            Triple(File(ctx.filesDir, "my_recording.m4a"), "ההקלטה שלי", "RECORDING"),
            Triple(File(ctx.filesDir, "picked_sound"), p.getString("sound_file_name", null) ?: "קובץ שמע", "FILE"),
        )
        olds.forEach { (f, name, mode) ->
            if (!f.exists()) return@forEach
            val v = runCatching { add(ctx, name, f.inputStream()) }.getOrNull()
            f.delete()
            if (v != null && oldMode == mode) SoundSettings.set(ctx, SoundChoice.One(v.id))
        }
        if (oldMode == "NONE") SoundSettings.set(ctx, SoundChoice.None)
    }
}

/** What plays with the alert. */
sealed class SoundChoice {
    object Siren : SoundChoice()
    object None : SoundChoice()
    object Random : SoundChoice()
    data class One(val voiceId: String) : SoundChoice()

    fun key(): String = when (this) {
        Siren -> "siren"
        None -> "none"
        Random -> "random"
        is One -> "voice:$voiceId"
    }

    companion object {
        fun parse(key: String?): SoundChoice = when {
            key == "none" -> None
            key == "random" -> Random
            key != null && key.startsWith("voice:") -> One(key.removePrefix("voice:"))
            else -> Siren
        }
    }
}

object SoundSettings {
    private const val KEY = "sound_choice"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("escape_mode", Context.MODE_PRIVATE)

    fun get(ctx: Context): SoundChoice {
        val c = SoundChoice.parse(prefs(ctx).getString(KEY, null))
        val voices = VoiceLibrary.list(ctx)
        return when {
            c is SoundChoice.One && voices.none { it.id == c.voiceId } -> SoundChoice.Siren
            c is SoundChoice.Random && voices.isEmpty() -> SoundChoice.Siren
            else -> c
        }
    }

    fun set(ctx: Context, choice: SoundChoice) {
        prefs(ctx).edit().putString(KEY, choice.key()).apply()
    }

    fun label(ctx: Context, choice: SoundChoice = get(ctx)): String = when (choice) {
        SoundChoice.Siren -> "🚨 סירנה (מובנית)"
        SoundChoice.None -> "🔇 בלי צליל (רק רטט)"
        SoundChoice.Random -> "🎲 קול אקראי מהרשימה בכל פעם"
        is SoundChoice.One -> "🗣 " + (VoiceLibrary.find(ctx, choice.voiceId)?.name ?: "קול")
    }
}

/**
 * Plays a sound once, at most [MAX_MS] long (a long recording is cut off).
 * Uses the alarm volume, so it is heard even when the ringer is on silent.
 */
object SoundPlayer {
    const val MAX_MS = 10_000L
    private const val TAG = "EscapeMode"

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var finishCurrent: (() -> Unit)? = null

    /** Plays what the settings say (for an alert or the test button). */
    fun play(ctx: Context, choice: SoundChoice = SoundSettings.get(ctx), onDone: () -> Unit = {}) {
        val voice = when (choice) {
            SoundChoice.None -> {
                stop(); onDone(); return
            }
            SoundChoice.Siren -> null
            SoundChoice.Random -> VoiceLibrary.list(ctx).randomOrNull()
            is SoundChoice.One -> VoiceLibrary.find(ctx, choice.voiceId)
        }
        if (voice == null) playSiren(ctx, onDone) else playVoice(ctx, voice, onDone)
    }

    fun playSiren(ctx: Context, onDone: () -> Unit = {}) = start(ctx, null, onDone)

    fun playVoice(ctx: Context, voice: Voice, onDone: () -> Unit = {}) =
        start(ctx, VoiceLibrary.file(ctx, voice.id), onDone)

    private fun start(ctx: Context, file: File?, onDone: () -> Unit) {
        stop()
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
            if (file == null) {
                mp.setDataSource(appCtx, Uri.parse("android.resource://${appCtx.packageName}/${R.raw.escape_siren}"))
            } else {
                mp.setDataSource(file.absolutePath)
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
