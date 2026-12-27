package com.zombieplay.redscreen

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock

/** Runs beside the red screen. If the screen stops responding, the app closes itself and the phone is free. */
class Watchdog(ctx: Context) {
    private val app = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var running = false
    @Volatile private var lastBeat = 0L

    fun start() {
        if (running) return
        running = true
        lastBeat = SystemClock.uptimeMillis()
        Thread({ watch() }, "red-screen-watchdog").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
    }

    private fun watch() {
        var missed = 0
        while (running) {
            val asked = SystemClock.uptimeMillis()
            main.post { lastBeat = SystemClock.uptimeMillis() }
            try {
                Thread.sleep(CHECK_MS)
            } catch (e: InterruptedException) {
                return
            }
            missed = if (lastBeat >= asked) 0 else missed + 1
            if (running && missed >= MISSES) die()
        }
    }

    private fun die() {
        // The note is written on its own thread: if storage is what hangs, the app still closes.
        val note = Thread { Store(app).trouble("המסך נתקע") }
        note.start()
        note.join(700)
        Process.killProcess(Process.myPid())
    }

    private companion object {
        const val CHECK_MS = 1000L
        const val MISSES = 3
    }
}
