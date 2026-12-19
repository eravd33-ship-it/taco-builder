package com.zombieplay.escapemode

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofenceStatusCodes
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices

/**
 * Registers the places with the Google Play services Geofencing API.
 * Play services watches the location for us and wakes [GeofenceReceiver]
 * on entry, even when the app is closed.
 */
object GeofenceManager {

    private fun pendingIntent(ctx: Context): PendingIntent {
        val intent = Intent(ctx, GeofenceReceiver::class.java)
        // Geofencing needs a mutable PendingIntent so it can add the event details.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(ctx, 0, intent, flags)
    }

    fun hasForegroundLocation(ctx: Context) = granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)

    fun hasBackgroundLocation(ctx: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            granted(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    fun hasAllPermissions(ctx: Context) = hasForegroundLocation(ctx) && hasBackgroundLocation(ctx)

    private fun granted(ctx: Context, perm: String) =
        ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED

    /** Replaces whatever is registered with the current list of places. */
    @SuppressLint("MissingPermission")
    fun registerAll(ctx: Context, onDone: (ok: Boolean, error: String?) -> Unit = { _, _ -> }) {
        val appCtx = ctx.applicationContext
        val client = LocationServices.getGeofencingClient(appCtx)
        val pi = pendingIntent(appCtx)
        val places = PlaceStore.places(appCtx)

        client.removeGeofences(pi).addOnCompleteListener {
            if (!hasAllPermissions(appCtx)) {
                onDone(false, "חסרה הרשאת מיקום \"כל הזמן\"")
                return@addOnCompleteListener
            }
            if (places.isEmpty()) {
                onDone(true, null)
                return@addOnCompleteListener
            }
            val fences = places.map { p ->
                Geofence.Builder()
                    .setRequestId(p.id)
                    .setCircularRegion(p.lat, p.lng, p.radius)
                    .setExpirationDuration(Geofence.NEVER_EXPIRE)
                    .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER)
                    .build()
            }
            val request = GeofencingRequest.Builder()
                // If you are already inside a place when it is turned on, alert right away.
                .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER)
                .addGeofences(fences)
                .build()
            client.addGeofences(request, pi)
                .addOnSuccessListener { onDone(true, null) }
                .addOnFailureListener { e -> onDone(false, describe(e)) }
        }
    }

    fun unregisterAll(ctx: Context) {
        val appCtx = ctx.applicationContext
        LocationServices.getGeofencingClient(appCtx).removeGeofences(pendingIntent(appCtx))
    }

    private fun describe(e: Exception): String {
        val code = (e as? ApiException)?.statusCode
        return when (code) {
            GeofenceStatusCodes.GEOFENCE_NOT_AVAILABLE ->
                "שירות המיקום לא זמין. ודאו שהמיקום בטלפון דלוק ושבחרתם \"אפשר כל הזמן\""
            GeofenceStatusCodes.GEOFENCE_TOO_MANY_GEOFENCES -> "יותר מדי מקומות (עד 100)"
            else -> e.message ?: "שגיאה לא ידועה"
        }
    }
}
