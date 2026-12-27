package com.zombieplay.redscreen

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Everything the app remembers. Each change is written to disk before the call returns. */
class Store(ctx: Context) {
    private val prefs: SharedPreferences = ctx.applicationContext.getSharedPreferences("state", Context.MODE_PRIVATE)

    private fun edit(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).commit()
    }

    // --- on / off ---

    var switchedOff: Boolean
        get() = prefs.getBoolean("switchedOff", false)
        set(v) = edit { putBoolean("switchedOff", v) }

    var army: Boolean
        get() = prefs.getBoolean("army", false)
        set(v) = edit { putBoolean("army", v) }

    var importantUntil: Long
        get() = prefs.getLong("importantUntil", 0)
        set(v) = edit { putLong("importantUntil", v) }

    var freeUntil: Long
        get() = prefs.getLong("freeUntil", 0)
        set(v) = edit { putLong("freeUntil", v) }

    val troubleUntil: Long get() = prefs.getLong("troubleUntil", 0)

    var hours: List<OffHours>
        get() = array("hours") { o ->
            OffHours(
                o.getJSONArray("days").let { d -> (0 until d.length()).map { DayOfWeek.of(d.getInt(it)) }.toSet() },
                o.getInt("start"), o.getInt("end"),
            )
        }
        set(v) = edit {
            putString("hours", JSONArray(v.map { h ->
                JSONObject().put("days", JSONArray(h.days.map { it.value })).put("start", h.startMin).put("end", h.endMin)
            }).toString())
        }

    fun offReason(shorts: Boolean = false): Off? = Rules.offReason(
        Switches(switchedOff, army, hours, importantUntil, freeUntil, troubleUntil), System.currentTimeMillis(), LocalDateTime.now(), shorts,
    )

    /** Something went wrong: stay off for an hour, so the phone is never stuck behind a faulty screen. */
    fun trouble(what: String) {
        val note = "תקלה, האפליקציה כיבתה את עצמה לשעה: $what"
        Log.i("RedScreen", note)
        // Together and at once: the process may be about to end.
        edit {
            putLong("troubleUntil", System.currentTimeMillis() + Rules.TROUBLE_MS)
            putString("log", withLine(note))
        }
    }

    /** Ends every temporary pause. Army mode, regular hours and a break from Shorts stay as they are. */
    fun resume() = edit {
        remove("troubleUntil")
        remove("importantUntil")
        remove("freeUntil")
    }

    // --- the hour of Shorts ---

    var shorts: ShortsTime
        get() = ShortsTime(prefs.getLong("shortsWatched", 0), prefs.getLong("shortsLastSeen", 0), prefs.getLong("shortsBreakUntil", 0))
        set(v) = edit {
            putLong("shortsWatched", v.watchedMs)
            putLong("shortsLastSeen", v.lastSeen)
            putLong("shortsBreakUntil", v.breakUntil)
        }

    /** For the checklist: until then Shorts are stopped at once. The hour itself is not touched. */
    var testUntil: Long
        get() = prefs.getLong("testUntil", 0)
        set(v) = edit { putLong("testUntil", v) }

    val testing get() = Rules.running(testUntil, System.currentTimeMillis(), Rules.TEST_MS)

    val shortsBlocked get() = testing || ShortsRule.inBreak(shorts, System.currentTimeMillis())

    // --- blocked YouTube channels ---

    var channels: List<String>
        get() = array("channels") { it.getString("name") }
        set(v) = edit { putString("channels", JSONArray(v.map { JSONObject().put("name", it) }).toString()) }

    // --- tasks ---

    var tasks: List<Task>
        get() = array("tasks") { o ->
            val steps = o.optJSONArray("steps") ?: JSONArray()
            Task(
                o.getLong("id"), o.getString("title"),
                (0 until steps.length()).map { i -> steps.getJSONObject(i).let { Step(it.getString("text"), it.optBoolean("done")) } },
                o.optBoolean("done"),
            )
        }
        set(v) = edit {
            putString("tasks", JSONArray(v.map { t ->
                JSONObject().put("id", t.id).put("title", t.title).put("done", t.done)
                    .put("steps", JSONArray(t.steps.map { JSONObject().put("text", it.text).put("done", it.done) }))
            }).toString())
        }

    // --- phone checklist ---

    /** "check2": the checks changed in 0.2, so the marks from before do not count. */
    fun checkResult(id: String): String? = prefs.getString("check2$id", null)
    fun setCheckResult(id: String, v: String?) = edit { if (v == null) remove("check2$id") else putString("check2$id", v) }

    /** "crash" or "hang": the next red screen breaks on purpose, once, to prove the phone stays usable. */
    var selfTest: String?
        get() = prefs.getString("selfTest", null)
        set(v) = edit { if (v == null) remove("selfTest") else putString("selfTest", v) }

    // --- log: what the app did and when. Never what was on the screen. ---

    fun log(line: String) {
        Log.i("RedScreen", line)
        prefs.edit().putString("log", withLine(line)).apply()
    }

    private fun withLine(line: String): String {
        val stamped = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss.SSS")) + "  " + line
        return (logText().lines().filter { it.isNotEmpty() } + stamped).takeLast(80).joinToString("\n")
    }

    fun logText(): String = prefs.getString("log", "").orEmpty()

    /** Unreadable data counts as empty instead of crashing. */
    private fun <T> array(key: String, read: (JSONObject) -> T): List<T> = try {
        val a = JSONArray(prefs.getString(key, "[]"))
        (0 until a.length()).map { read(a.getJSONObject(it)) }
    } catch (e: Exception) {
        emptyList()
    }
}
