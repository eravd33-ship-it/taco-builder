package com.zombieplay.escapemode

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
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
import java.io.File
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var placesBox: LinearLayout
    private lateinit var soundLabel: TextView
    private var recorder: MediaRecorder? = null
    private val io = Executors.newSingleThreadExecutor()
    /** A downloaded update waiting for the "install unknown apps" permission. */
    private var pendingInstall: File? = null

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

    private val micLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startRecording() else toast("בלי הרשאת מיקרופון אי אפשר להקליט")
        }

    private val pickSoundLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) savePickedSound(uri)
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

        soundLabel = findViewById(R.id.soundLabel)
        findViewById<Button>(R.id.soundChoose).setOnClickListener { chooseSound() }
        findViewById<Button>(R.id.soundRecord).setOnClickListener {
            if (granted(Manifest.permission.RECORD_AUDIO)) startRecording()
            else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        findViewById<Button>(R.id.soundPick).setOnClickListener {
            pickSoundLauncher.launch(arrayOf("audio/*"))
        }
        findViewById<Button>(R.id.soundPlay).setOnClickListener { SoundPlayer.play(this) }

        findViewById<TextView>(R.id.version).text = "גרסה " + Updater.currentName(this)
        findViewById<Button>(R.id.checkUpdate).setOnClickListener { checkForUpdate(manual = true) }
        UpdateWorker.schedule(this)
        if (savedInstanceState == null) checkForUpdate(manual = false)
    }

    override fun onStop() {
        super.onStop()
        cancelRecording()
    }

    override fun onResume() {
        super.onResume()
        // Back from the "install unknown apps" settings screen
        pendingInstall?.let { apk ->
            if (canInstall()) {
                pendingInstall = null
                startActivity(Updater.installIntent(this, apk))
            }
        }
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

    // ---- Sound ----

    private fun chooseSound() {
        val options = mutableListOf(SoundMode.SIREN)
        if (SoundSettings.recordingFile(this).exists()) options += SoundMode.RECORDING
        if (SoundSettings.pickedFile(this).exists()) options += SoundMode.FILE
        options += SoundMode.NONE
        val current = options.indexOf(SoundSettings.mode(this))
        AlertDialog.Builder(this)
            .setTitle("איזה צליל להשמיע?")
            .setSingleChoiceItems(options.map { SoundSettings.label(this, it) }.toTypedArray(), current) { d, which ->
                SoundSettings.setMode(this, options[which])
                SoundPlayer.play(this)
                refresh()
                d.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun startRecording() {
        SoundPlayer.stop()
        val temp = File(cacheDir, "recording_tmp.m4a")
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this)
        else @Suppress("DEPRECATION") MediaRecorder()
        try {
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(128_000)
            rec.setAudioSamplingRate(44_100)
            rec.setMaxDuration(SoundPlayer.MAX_MS.toInt())
            rec.setOutputFile(temp.absolutePath)
            rec.prepare()
            rec.start()
        } catch (e: Exception) {
            rec.release()
            toast("לא הצלחתי להתחיל להקליט")
            return
        }
        recorder = rec

        val dialog = AlertDialog.Builder(this)
            .setTitle("🎙 מקליט…")
            .setMessage("דברו עכשיו. עד ${SoundPlayer.MAX_MS / 1000} שניות.\nלמשל: \"זומבי! לברוח מפה!\"")
            .setCancelable(false)
            .setPositiveButton("⏹ עצור ושמור") { _, _ -> finishRecording(temp) }
            .setNegativeButton(R.string.cancel) { _, _ -> cancelRecording() }
            .show()
        rec.setOnInfoListener { _, what, _ ->
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                dialog.dismiss()
                finishRecording(temp)
            }
        }
    }

    private fun finishRecording(temp: File) {
        val rec = recorder ?: return
        recorder = null
        val ok = try {
            rec.stop()
            true
        } catch (e: RuntimeException) {
            false // stopped too quickly, nothing was recorded
        } finally {
            rec.release()
        }
        if (!ok || !temp.exists() || temp.length() == 0L) {
            temp.delete()
            toast("ההקלטה קצרה מדי, נסו שוב")
            return
        }
        temp.copyTo(SoundSettings.recordingFile(this), overwrite = true)
        temp.delete()
        SoundSettings.setMode(this, SoundMode.RECORDING)
        refresh()
        toast("ההקלטה נשמרה ותושמע בכל התראה")
        SoundPlayer.play(this)
    }

    private fun cancelRecording() {
        val rec = recorder ?: return
        recorder = null
        runCatching { rec.stop() }
        rec.release()
        File(cacheDir, "recording_tmp.m4a").delete()
    }

    /** Copies the chosen audio file into the app, so it keeps working even if the original is moved. */
    private fun savePickedSound(uri: Uri) {
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "קובץ שמע"
        val temp = File(cacheDir, "picked_tmp")
        try {
            val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException("no stream")
            input.use { inp ->
                temp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > 30L * 1024 * 1024) throw IllegalStateException("too big")
                        out.write(buf, 0, n)
                    }
                }
            }
            temp.copyTo(SoundSettings.pickedFile(this), overwrite = true)
        } catch (e: Exception) {
            toast(if (e.message == "too big") "הקובץ גדול מדי (עד 30MB)" else "לא הצלחתי לקרוא את הקובץ")
            return
        } finally {
            temp.delete()
        }
        SoundSettings.setPickedName(this, name)
        SoundSettings.setMode(this, SoundMode.FILE)
        refresh()
        toast("נבחר: $name (מושמעות עד ${SoundPlayer.MAX_MS / 1000} השניות הראשונות)")
        SoundPlayer.play(this)
    }

    // ---- Updates ----

    private fun checkForUpdate(manual: Boolean) {
        if (manual) toast("בודק עדכונים…")
        io.execute {
            val release = runCatching { Updater.newerThanInstalled(this) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val r = release.getOrNull()
                when {
                    r != null -> offerUpdate(r)
                    release.isFailure && manual -> toast("לא הצלחתי לבדוק. יש אינטרנט?")
                    manual -> toast("יש לך את הגרסה האחרונה ✅")
                }
            }
        }
    }

    private fun offerUpdate(release: Updater.Release) {
        AlertDialog.Builder(this)
            .setTitle("🆕 יש עדכון: ${release.name}")
            .setMessage(release.notes.ifBlank { "גרסה חדשה של מצב בריחה מוכנה." })
            .setPositiveButton("עדכן עכשיו") { _, _ -> downloadAndInstall(release) }
            .setNegativeButton("אחר כך", null)
            .show()
    }

    private fun downloadAndInstall(release: Updater.Release) {
        toast("מוריד את העדכון…")
        io.execute {
            val apk = runCatching { Updater.download(this, release) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                apk.onSuccess { install(it) }.onFailure { toast("ההורדה נכשלה, נסו שוב") }
            }
        }
    }

    private fun canInstall() =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()

    private fun install(apk: File) {
        if (canInstall()) {
            startActivity(Updater.installIntent(this, apk))
            return
        }
        // One time only: Android asks to allow this app to install its own updates.
        pendingInstall = apk
        AlertDialog.Builder(this)
            .setTitle("אישור חד-פעמי")
            .setMessage("כדי שמצב בריחה יוכל להתקין את העדכונים של עצמו, הפעילו במסך הבא \"אפשר ממקור זה\" וחזרו לאפליקציה.")
            .setPositiveButton(R.string.ok) { _, _ ->
                startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                )
            }
            .setNegativeButton(R.string.cancel) { _, _ -> pendingInstall = null }
            .show()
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
        soundLabel.text = "הצליל הנוכחי: " + SoundSettings.label(this)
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
