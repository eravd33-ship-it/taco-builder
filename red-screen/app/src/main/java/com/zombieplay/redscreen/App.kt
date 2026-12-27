package com.zombieplay.redscreen

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val system = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            // Remember the crash first, so that the red screen does not come straight back.
            try {
                Store(this).trouble("קריסה ${e.javaClass.simpleName} ${e.stackTrace.firstOrNull()}")
            } catch (ignored: Throwable) {
            }
            system?.uncaughtException(thread, e)
        }
    }
}
