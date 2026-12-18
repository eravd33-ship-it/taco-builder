package com.zombieplay.escapemode

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Android forgets all geofences after a restart or an app update, so register them again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return
        if (!PlaceStore.isEnabled(context)) return

        val pending = goAsync()
        GeofenceManager.registerAll(context) { _, _ -> pending.finish() }
    }
}
