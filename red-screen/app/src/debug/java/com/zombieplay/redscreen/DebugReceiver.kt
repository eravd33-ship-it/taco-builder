package com.zombieplay.redscreen

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.time.DayOfWeek
import java.time.LocalTime

/** adb shell am broadcast -n com.zombieplay.redscreen/.DebugReceiver --es cmd ... --es arg ... */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val s = Store(ctx)
        val arg = intent.getStringExtra("arg").orEmpty()
        val now = LocalTime.now().let { it.hour * 60 + it.minute }
        when (intent.getStringExtra("cmd")) {
            "reset" -> { s.army = false; s.hours = emptyList(); s.tasks = emptyList(); s.channels = emptyList(); s.selfTest = null; s.resume() }
            "resume" -> s.resume()
            "important_ends" -> { s.importantUntil = System.currentTimeMillis() + 2000; WatchService.checkAt(s.importantUntil) }
            "hours_now" -> s.hours = listOf(OffHours(DayOfWeek.entries.toSet(), (now + 1440 - 60) % 1440, (now + 60) % 1440))
            "hours_other" -> s.hours = listOf(OffHours(DayOfWeek.entries.toSet(), (now + 120) % 1440, (now + 180) % 1440))
            "task" -> s.tasks = listOfNotNull(Tasks.parse(1, arg.replace("|", "\n")))
            "channels" -> s.channels = Channels.parse(arg.replace("|", "\n"))
            "self_test" -> s.selfTest = arg
        }
        WatchService.refresh()
        val minutes = (s.importantUntil - System.currentTimeMillis() + 30_000) / 60_000
        Log.i(
            "RedState",
            "running=${WatchService.isRunning} off=${s.offReason()} army=${s.army} important=$minutes " +
                "channels=${s.channels} hours=${s.hours.map { "${it.days.size}d ${it.startMin}-${it.endMin}" }} tasks=${s.tasks.joinToString { t -> "${t.done}:" + t.steps.joinToString("") { if (it.done) "x" else "-" } }} nonce=${intent.getStringExtra("nonce")}",
        )
    }
}
