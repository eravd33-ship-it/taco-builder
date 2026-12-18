package com.zombieplay.escapemode

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

class MainActivity : ComponentActivity() {

    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var placesBox: LinearLayout

    /** What to do after the location permission dialog closes. */
    private var afterForeground: (() -> Unit)? = null

    private val notificationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { askForeground() }

    private val foregroundLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val next = afterForeground
            afterForeground = null
            if (GeofenceManager.hasForegroundLocation(this)) {
                next?.invoke()
            } else {
                toast("בלי הרשאת מיקום האפליקציה לא יכולה לעבוד")
            }
        }

    private val backgroundLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { finishEnable() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Alarm.ensureChannel(this)

        status = findViewById(R.id.status)
        toggle = findViewById(R.id.toggle)
        placesBox = findViewById(R.id.places)

        toggle.setOnClickListener {
            if (PlaceStore.isEnabled(this)) disable() else enable()
        }
        findViewById<Button>(R.id.test).setOnClickListener {
            Alarm.fire(this, "בדיקה", 1)
        }
        findViewById<Button>(R.id.addHere).setOnClickListener { addCurrentLocation() }
        findViewById<Button>(R.id.addCoords).setOnClickListener { showPlaceDialog(null, null) }
    }

    override fun onResume() {
        super.onResume()
        // Geofences can be dropped by the system (location turned off, Play services update),
        // so every time the app is opened they are registered again.
        if (PlaceStore.isEnabled(this) && GeofenceManager.hasAllPermissions(this)) {
            GeofenceManager.registerAll(this)
        }
        refresh()
    }

    // ---- Turning it on: notifications -> location -> "all the time" location ----

    private fun enable() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !granted(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            askForeground()
        }
    }

    private fun askForeground() {
        if (GeofenceManager.hasForegroundLocation(this)) {
            askBackground()
            return
        }
        afterForeground = { askBackground() }
        foregroundLauncher.launch(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        )
    }

    private fun askBackground() {
        if (GeofenceManager.hasBackgroundLocation(this)) {
            finishEnable()
            return
        }
        // Android only allows asking for this one after the normal location permission,
        // and on Android 11+ it opens the settings screen.
        AlertDialog.Builder(this)
            .setTitle(R.string.bg_title)
            .setMessage(R.string.bg_msg)
            .setPositiveButton(R.string.ok) { _, _ ->
                backgroundLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun finishEnable() {
        if (!GeofenceManager.hasAllPermissions(this)) {
            toast("צריך לבחור \"אפשר כל הזמן\" בהרשאת המיקום")
            refresh()
            return
        }
        PlaceStore.setEnabled(this, true)
        GeofenceManager.registerAll(this) { ok, error ->
            toast(if (ok) "🧟 מצב בריחה פעיל!" else "לא הצלחתי להפעיל: $error")
            if (!ok) PlaceStore.setEnabled(this, false)
            refresh()
        }
        refresh()
    }

    private fun disable() {
        PlaceStore.setEnabled(this, false)
        GeofenceManager.unregisterAll(this)
        refresh()
    }

    // ---- Places ----

    @SuppressLint("MissingPermission")
    private fun addCurrentLocation() {
        if (!GeofenceManager.hasForegroundLocation(this)) {
            afterForeground = { addCurrentLocation() }
            foregroundLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
            return
        }
        toast("מאתר מיקום…")
        LocationServices.getFusedLocationProviderClient(this)
            .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
            .addOnSuccessListener { loc ->
                if (loc == null) {
                    toast("לא הצלחתי למצוא את המיקום. ודאו שהמיקום בטלפון דלוק")
                } else {
                    showPlaceDialog(loc.latitude, loc.longitude)
                }
            }
            .addOnFailureListener { toast("לא הצלחתי למצוא את המיקום") }
    }

    /** Asks for a name (and coordinates, if not given) and adds the place. */
    private fun showPlaceDialog(lat: Double?, lng: Double?) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val name = EditText(this).apply { hint = "שם המקום (למשל: הסניף ליד העבודה)" }
        val coords = EditText(this).apply {
            hint = "קואורדינטות, למשל 32.0755, 34.7754"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val radius = EditText(this).apply {
            hint = "רדיוס במטרים"
            setText(Place.DEFAULT_RADIUS.toInt().toString())
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        form.addView(name)
        if (lat == null) {
            form.addView(coords)
            form.addView(TextView(this).apply {
                text = "טיפ: בגוגל מפות לוחצים לחיצה ארוכה על המקום ומעתיקים את המספרים שמופיעים למעלה."
                textSize = 12f
            })
        }
        form.addView(radius)

        AlertDialog.Builder(this)
            .setTitle(if (lat == null) "מקום חדש לפי קואורדינטות" else "להוסיף את המקום הנוכחי?")
            .setView(form)
            .setPositiveButton(R.string.ok) { _, _ ->
                val point = if (lat != null && lng != null) lat to lng else parseCoords(coords.text.toString())
                if (point == null) {
                    toast("לא הבנתי את הקואורדינטות. כתבו למשל: 32.0755, 34.7754")
                    return@setPositiveButton
                }
                val r = radius.text.toString().toFloatOrNull()?.coerceIn(100f, 5000f) ?: Place.DEFAULT_RADIUS
                val placeName = name.text.toString().trim().ifEmpty { "מקום מסוכן" }
                PlaceStore.add(this, placeName, point.first, point.second, r)
                onPlacesChanged()
                toast("נוסף: $placeName")
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun parseCoords(text: String): Pair<Double, Double>? {
        val nums = Regex("-?\\d+(?:\\.\\d+)?").findAll(text).map { it.value.toDouble() }.toList()
        if (nums.size < 2) return null
        val (lat, lng) = nums
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        return lat to lng
    }

    private fun confirmDelete(place: Place) {
        AlertDialog.Builder(this)
            .setMessage("למחוק את \"${place.name}\"?")
            .setPositiveButton(R.string.delete) { _, _ ->
                PlaceStore.remove(this, place.id)
                onPlacesChanged()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun onPlacesChanged() {
        if (PlaceStore.isEnabled(this)) {
            GeofenceManager.registerAll(this) { ok, error -> if (!ok) toast("שגיאה: $error") }
        }
        refresh()
    }

    // ---- Screen ----

    private fun refresh() {
        val enabled = PlaceStore.isEnabled(this)
        val permsOk = GeofenceManager.hasAllPermissions(this)
        status.text = when {
            enabled && permsOk -> getString(R.string.status_on)
            enabled -> "⚠️ חסרה הרשאת מיקום \"כל הזמן\". לחצו כבה ואז הפעל שוב"
            else -> getString(R.string.status_off)
        }
        toggle.setText(if (enabled) R.string.btn_disable else R.string.btn_enable)
        renderPlaces()
    }

    private fun renderPlaces() {
        placesBox.removeAllViews()
        val places = PlaceStore.places(this)
        if (places.isEmpty()) {
            placesBox.addView(TextView(this).apply {
                text = "אין מקומות. הוסיפו מקום למטה."
                setTextColor(ContextCompat.getColor(context, R.color.zombie_text))
            })
            return
        }
        val pad = (12 * resources.displayMetrics.density).toInt()
        places.forEach { place ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.card)
                setPadding(pad, pad / 2, pad / 2, pad / 2)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = pad / 2 }
            }
            val label = TextView(this).apply {
                text = "📍 ${place.name}\nרדיוס ${place.radius.toInt()} מ׳ · לחצו לפתיחה במפה"
                setTextColor(ContextCompat.getColor(context, R.color.zombie_text))
                textSize = 15f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { openMap(place) }
            }
            val delete = Button(this).apply {
                text = "🗑"
                setOnClickListener { confirmDelete(place) }
            }
            row.addView(label)
            row.addView(delete)
            placesBox.addView(row)
        }
    }

    private fun openMap(place: Place) {
        val uri = Uri.parse("geo:${place.lat},${place.lng}?q=${place.lat},${place.lng}(${Uri.encode(place.name)})")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: Exception) {
            toast("${place.lat}, ${place.lng}")
        }
    }

    private fun granted(perm: String) =
        ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
