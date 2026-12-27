package com.zombieplay.redscreen

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A time to show, such as 05:12. */
fun clock(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))

/** Regular hours in which the app is off. May cross midnight; the same start and end means the whole day. */
data class OffHours(val days: Set<DayOfWeek>, val startMin: Int, val endMin: Int) {
    fun contains(t: LocalDateTime): Boolean {
        val m = t.hour * 60 + t.minute
        val today = t.dayOfWeek in days
        val yesterday = t.dayOfWeek.minus(1) in days
        return when {
            startMin == endMin -> today
            startMin < endMin -> today && m >= startMin && m < endMin
            else -> (today && m >= startMin) || (yesterday && m < endMin)
        }
    }
}

/** Why the red screen may not appear right now. */
enum class Off { SWITCHED_OFF, ARMY, HOURS, IMPORTANT, TASK_DONE, TROUBLE }

/** The whole on/off state. Times are System.currentTimeMillis(). */
data class Switches(
    val switchedOff: Boolean = false,
    val army: Boolean = false,
    val hours: List<OffHours> = emptyList(),
    val importantUntil: Long = 0,
    val freeUntil: Long = 0,
    val troubleUntil: Long = 0,
)

object Rules {
    const val MINUTE = 60_000L

    /** "Something important": everything is off for an hour. */
    const val IMPORTANT_MS = 60 * MINUTE

    /** After finishing a task TikTok and the blocked channels are open for a while. Shorts have their own hour. */
    const val FREE_MS = 15 * MINUTE

    /** After a crash or a hang the app stays out of the way. */
    const val TROUBLE_MS = 60 * MINUTE

    /** The checklist's test mode ends by itself. */
    const val TEST_MS = 60 * MINUTE

    fun offReason(s: Switches, now: Long, local: LocalDateTime, shorts: Boolean = false): Off? = when {
        s.switchedOff -> Off.SWITCHED_OFF
        s.army -> Off.ARMY
        s.hours.any { it.contains(local) } -> Off.HOURS
        running(s.troubleUntil, now, TROUBLE_MS) -> Off.TROUBLE
        running(s.importantUntil, now, IMPORTANT_MS) -> Off.IMPORTANT
        !shorts && running(s.freeUntil, now, FREE_MS) -> Off.TASK_DONE
        else -> null
    }

    /** Twice the length is the limit, so a clock that was moved back cannot switch the app off for good. */
    fun running(until: Long, now: Long, length: Long) = until > now && until - now <= 2 * length
}

/** How much of the hour of Shorts was watched. Times are System.currentTimeMillis(). */
data class ShortsTime(val watchedMs: Long = 0, val lastSeen: Long = 0, val breakUntil: Long = 0)

/** Shorts are open for an hour of watching, and then closed for six. */
object ShortsRule {
    const val LIMIT_MS = 60 * Rules.MINUTE
    const val BREAK_MS = 6 * 60 * Rules.MINUTE

    fun inBreak(s: ShortsTime, now: Long) = Rules.running(s.breakUntil, now, BREAK_MS)

    /** What is left of the hour. Six hours without Shorts, by choice or in a break, bring back a full one. */
    fun left(s: ShortsTime, now: Long): Long = when {
        inBreak(s, now) -> 0
        s.breakUntil != 0L || now - s.lastSeen >= BREAK_MS -> LIMIT_MS
        else -> LIMIT_MS - s.watchedMs
    }

    fun watched(s: ShortsTime, now: Long, ms: Long): ShortsTime {
        if (inBreak(s, now)) return s
        val left = left(s, now) - ms
        return if (left <= 0) ShortsTime(0, now, now + BREAK_MS) else ShortsTime(LIMIT_MS - left, now)
    }
}

data class Step(val text: String, val done: Boolean = false)

data class Task(val id: Long, val title: String, val steps: List<Step> = emptyList(), val done: Boolean = false) {
    val started get() = !done && steps.any { it.done }
}

/** A task is only ever changed by ticking it. Leaving the red screen changes nothing. */
object Tasks {
    fun current(all: List<Task>): Task? = all.firstOrNull { it.started } ?: all.firstOrNull { !it.done }

    fun tick(all: List<Task>, id: Long, step: Int, done: Boolean): List<Task> = all.map { t ->
        if (t.id != id) t else t.copy(steps = t.steps.mapIndexed { i, s -> if (i == step) s.copy(done = done) else s })
    }

    fun finish(all: List<Task>, id: Long): List<Task> = all.map { if (it.id == id) it.copy(done = true) else it }

    fun reopen(all: List<Task>, id: Long): List<Task> = all.map { t ->
        if (t.id == id) t.copy(done = false, steps = t.steps.map { it.copy(done = false) }) else t
    }

    /** First line is the task, every further line is a step. */
    fun parse(id: Long, text: String): Task? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val title = lines.firstOrNull() ?: return null
        return Task(id, title, lines.drop(1).map { Step(it) })
    }
}
