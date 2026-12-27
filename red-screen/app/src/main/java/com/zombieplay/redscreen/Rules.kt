package com.zombieplay.redscreen

import java.time.DayOfWeek
import java.time.LocalDateTime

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
enum class Off { ARMY, HOURS, IMPORTANT, TASK_DONE, TROUBLE }

/** The whole on/off state. Times are System.currentTimeMillis(). */
data class Switches(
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

    /** After finishing a task Shorts and TikTok are open for a while. */
    const val FREE_MS = 15 * MINUTE

    /** After a crash or a hang the app stays out of the way. */
    const val TROUBLE_MS = 60 * MINUTE

    fun offReason(s: Switches, now: Long, local: LocalDateTime): Off? = when {
        s.army -> Off.ARMY
        s.hours.any { it.contains(local) } -> Off.HOURS
        running(s.troubleUntil, now, TROUBLE_MS) -> Off.TROUBLE
        running(s.importantUntil, now, IMPORTANT_MS) -> Off.IMPORTANT
        running(s.freeUntil, now, FREE_MS) -> Off.TASK_DONE
        else -> null
    }

    /** Twice the length is the limit, so a clock that was moved back cannot switch the app off for good. */
    private fun running(until: Long, now: Long, length: Long) = until > now && until - now <= 2 * length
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
