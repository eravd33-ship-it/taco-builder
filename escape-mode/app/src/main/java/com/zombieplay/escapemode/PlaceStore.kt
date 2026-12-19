package com.zombieplay.escapemode

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class Place(
    val id: String,
    val name: String,
    val lat: Double,
    val lng: Double,
    val radius: Float = DEFAULT_RADIUS,
) {
    companion object {
        const val DEFAULT_RADIUS = 150f
    }
}

/** Saves the list of places and the on/off switch on the phone. */
object PlaceStore {
    private const val PREFS = "escape_mode"
    private const val KEY_PLACES = "places"
    private const val KEY_ENABLED = "enabled"

    /** The places the app starts with. All of them can be deleted, and more can be added. */
    private val DEFAULT_PLACES = listOf(
        Place("dizengoff_center", "דיזנגוף סנטר", 32.0755, 34.7754),
        Place("azrieli_center", "מרכז עזריאלי", 32.0745, 34.7920),
        Place("sarona_market", "שרונה מרקט", 32.0712, 34.7868),
        Place("ramat_aviv_mall", "קניון רמת אביב", 32.1123, 34.7958),
        Place("tel_aviv_port", "נמל תל אביב", 32.0975, 34.7735),
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun places(ctx: Context): List<Place> {
        val raw = prefs(ctx).getString(KEY_PLACES, null) ?: return DEFAULT_PLACES
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Place(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    lat = o.getDouble("lat"),
                    lng = o.getDouble("lng"),
                    radius = o.optDouble("radius", Place.DEFAULT_RADIUS.toDouble()).toFloat(),
                )
            }
        } catch (e: Exception) {
            DEFAULT_PLACES
        }
    }

    fun save(ctx: Context, places: List<Place>) {
        val arr = JSONArray()
        places.forEach { p ->
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("lat", p.lat)
                    .put("lng", p.lng)
                    .put("radius", p.radius.toDouble())
            )
        }
        prefs(ctx).edit().putString(KEY_PLACES, arr.toString()).apply()
    }

    fun add(ctx: Context, name: String, lat: Double, lng: Double, radius: Float) {
        save(ctx, places(ctx) + Place(UUID.randomUUID().toString(), name, lat, lng, radius))
    }

    fun remove(ctx: Context, id: String) {
        save(ctx, places(ctx).filterNot { it.id == id })
    }

    fun find(ctx: Context, id: String): Place? = places(ctx).firstOrNull { it.id == id }

    fun isEnabled(ctx: Context) = prefs(ctx).getBoolean(KEY_ENABLED, false)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }
}
