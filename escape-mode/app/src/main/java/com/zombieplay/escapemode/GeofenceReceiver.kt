package com.zombieplay.escapemode

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofenceStatusCodes
import com.google.android.gms.location.GeofencingEvent

/** Woken by Play services when the phone enters one of the places. Works with the app closed. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) {
            Log.w(TAG, "Geofence error: " + GeofenceStatusCodes.getStatusCodeString(event.errorCode))
            return
        }
        if (event.geofenceTransition != Geofence.GEOFENCE_TRANSITION_ENTER) return
        if (!PlaceStore.isEnabled(context)) return

        event.triggeringGeofences.orEmpty().forEach { fence ->
            val place = PlaceStore.find(context, fence.requestId)
            Alarm.fire(context, place?.name ?: "מקום מסוכן", fence.requestId.hashCode())
        }
    }

    companion object {
        private const val TAG = "EscapeMode"
    }
}
