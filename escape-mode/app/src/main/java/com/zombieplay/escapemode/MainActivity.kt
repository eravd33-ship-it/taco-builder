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
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.Switch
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
    private lateinit var statusCard: LinearLayout
    private lateinit var statusIcon: ImageView
    private lateinit var enabledSwitch: Switch
    private lateinit var placesBox: LinearLayout
    private lateinit var soundLabel: TextView
    private lateinit var voicesBox: LinearLayout
    /** Whose voice is being recorded (kept while the microphone permission is asked). */
    private var pendingRecordName: String? = null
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
            if (uri != null) importVoice(uri)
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

        statusCard = findViewById(R.id.statusCard)
        statusIcon = findViewById(R.id.statusIcon)
        enabledSwitch = findViewById(R.id.enabledSwitch)
        toggle.setOnClickListener {
            if (PlaceStore.isEnabled(this)) disable() else enable()
        }
        findViewById<Button>(R.id.test).setOnClickListener {
            Alarm.fire(this, "בדיקה", 1)
        }
        findViewById<Button>(R.id.addHere).setOnClickListener { addCurrentLocation() }
        findViewById<Button>(R.id.addCoords).setOnClickListener { showLinkDialog() }

        soundLabel = findViewById(R.id.soundLabel)
        findViewById<Button>(R.id.soundChoose).setOnClickListener { chooseSound() }
        voicesBox = findViewById(R.id.voices)
        findViewById<Button>(R.id.soundRecord).setOnClickListener { recordNewVoice() }
        findViewById<Button>(R.id.soundPick).setOnClickListener {
            pickSoundLauncher.launch(arrayOf("audio/*"))
        }
        findViewById<Button>(R.id.soundPlay).setOnClickListener { SoundPlayer.play(this) }

        findViewById<TextView>(R.id.version).text = "גרסה " + Updater.currentName(this)
        findViewById<Button>(R.id.checkUpdate).setOnClickListener { checkForUpdate(manual = true) }
        UpdateWorker.schedule(this)
        if (savedInstanceState == null) {
            checkForUpdate(manual = false)
            handleShare(intent) // opened by "share" from WhatsApp etc.
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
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
        val lm = getSystemService(android.location.LocationManager::class.java)
        if (!androidx.core.location.LocationManagerCompat.isLocationEnabled(lm)) {
            AlertDialog.Builder(this)
                .setTitle("המיקום בטלפון כבוי")
                .setMessage("כדי למצוא איפה אתם, צריך להדליק את המיקום. אחרי שמדליקים, חוזרים ולוחצים שוב.")
                .setPositiveButton("להגדרות") { _, _ ->
                    startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        toast("מאתר מיקום…")
        val fused = LocationServices.getFusedLocationProviderClient(this)
        val fallbackToLast = {
            fused.lastLocation
                .addOnSuccessListener { last ->
                    if (last != null) showPlaceDialog(last.latitude, last.longitude, null)
                    else toast("לא הצלחתי למצוא את המיקום. נסו ליד חלון או בחוץ, או הוסיפו לפי שם")
                }
                .addOnFailureListener { toast("לא הצלחתי למצוא את המיקום") }
        }
        fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
            .addOnSuccessListener { loc ->
                if (loc != null) showPlaceDialog(loc.latitude, loc.longitude, null) else fallbackToLast()
            }
            .addOnFailureListener { fallbackToLast() }
    }

    /** Asks for a link (Google Maps, Waze) or coordinates; prefilled from the clipboard if it holds one. */
    private fun showLinkDialog() {
        val pad = dp(16)
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val input = EditText(this).apply {
            hint = "קישור, שם מקום או כתובת"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            maxLines = 3
        }
        val clip = (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (clip != null && (LocationLink.findUrl(clip) != null || LocationLink.parseOffline(clip) != null)) {
            input.setText(clip.trim())
        }
        form.addView(input)
        form.addView(TextView(this).apply {
            text = "אפשר לכתוב שם או כתובת, למשל: דיזנגוף סנטר.\n" +
                "בגוגל מפות: פותחים את המקום ← שיתוף ← העתקת קישור.\n" +
                "ב-Waze: פותחים את המקום ← שיתוף ← העתקה.\n" +
                "אפשר גם לשתף ישר מגוגל מפות או מ-Waze אל מצב בריחה."
            textSize = 12f
            setPadding(0, pad / 2, 0, 0)
        })
        AlertDialog.Builder(this)
            .setTitle("🔗 מקום חדש")
            .setView(form)
            .setPositiveButton(R.string.ok) { _, _ -> addPlaceFromText(input.text.toString()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Finds the location in a link, shared text, or a typed name/address, then asks for a name.
     * Short links need the internet; names and addresses are looked up with Android's geocoder.
     */
    private fun addPlaceFromText(text: String) {
        if (text.isBlank()) return
        LocationLink.parseOffline(text)?.let { showPlaceDialog(it.lat, it.lng, it.name); return }
        toast("מחפש את המקום…")
        io.execute {
            val lookup = runCatching { LocationLink.lookup(text) }
                .getOrElse { LocationLink.Lookup(null, LocationLink.placeQuery(text)) }
            val query = lookup.query
            val found = lookup.result ?: query?.let { geocode(it) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (found != null) {
                    showPlaceDialog(found.lat, found.lng, found.name ?: query?.substringBefore(',')?.take(40))
                } else {
                    toast("לא מצאתי את המקום. נסו לכתוב שם או כתובת, למשל: דיזנגוף סנטר תל אביב")
                }
            }
        }
    }

    /** A place name or address to coordinates, preferring results in Israel. Blocking. */
    private fun geocode(query: String): LocationLink.Result? {
        if (!android.location.Geocoder.isPresent()) return null
        val g = android.location.Geocoder(this, java.util.Locale("iw", "IL"))
        return try {
            @Suppress("DEPRECATION")
            val hit = g.getFromLocationName(query, 1, 29.4, 34.2, 33.4, 35.95)?.firstOrNull()
                ?: @Suppress("DEPRECATION") g.getFromLocationName(query, 1)?.firstOrNull()
            hit?.let { LocationLink.Result(it.latitude, it.longitude, null) }
        } catch (e: Exception) {
            null
        }
    }

    /** Asks for a name and radius for a found location and adds the place. */
    private fun showPlaceDialog(lat: Double, lng: Double, suggestedName: String?) {
        val pad = dp(16)
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val name = EditText(this).apply {
            hint = "שם המקום (למשל: הסניף ליד העבודה)"
            if (suggestedName != null) setText(suggestedName)
        }
        val radius = EditText(this).apply {
            hint = "רדיוס במטרים"
            setText(Place.DEFAULT_RADIUS.toInt().toString())
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        form.addView(name)
        form.addView(radius)
        form.addView(TextView(this).apply {
            text = "📍 %.5f, %.5f · לחצו \"במפה\" כדי לבדוק".format(java.util.Locale.US, lat, lng)
            textSize = 12f
            setPadding(0, pad / 2, 0, 0)
        })

        AlertDialog.Builder(this)
            .setTitle("להוסיף את המקום?")
            .setView(form)
            .setPositiveButton(R.string.ok) { _, _ ->
                val r = radius.text.toString().toFloatOrNull()?.coerceIn(100f, 5000f) ?: Place.DEFAULT_RADIUS
                val placeName = name.text.toString().trim().ifEmpty { "מקום מסוכן" }
                PlaceStore.add(this, placeName, lat, lng, r)
                onPlacesChanged()
                toast("נוסף: $placeName")
            }
            .setNeutralButton("במפה", null)
            .setNegativeButton(R.string.cancel, null)
            .show()
            .also { d ->
                // "On the map" opens the map without closing the dialog.
                d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    openMap(Place("preview", name.text.toString().ifBlank { "מקום" }, lat, lng))
                }
            }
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

    // ---- Sound and voices ----

    private fun chooseSound() {
        val voices = VoiceLibrary.list(this)
        val options = mutableListOf<SoundChoice>(SoundChoice.Siren)
        if (voices.size >= 2) options += SoundChoice.Random
        voices.forEach { options += SoundChoice.One(it.id) }
        options += SoundChoice.None
        val current = options.indexOf(SoundSettings.get(this))
        AlertDialog.Builder(this)
            .setTitle("מה להשמיע בהתראה?")
            .setSingleChoiceItems(options.map { SoundSettings.label(this, it) }.toTypedArray(), current) { d, which ->
                SoundSettings.set(this, options[which])
                SoundPlayer.play(this)
                refresh()
                d.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Asks for a name, e.g. whose voice it is. */
    private fun askVoiceName(title: String, default: String, onName: (String) -> Unit) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val input = EditText(this).apply {
            hint = "למשל: אמא, יוסי, הבוס"
            setText(default)
            setSelection(text.length)
        }
        val box = LinearLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(R.string.ok) { _, _ -> onName(input.text.toString().trim().ifEmpty { default.ifEmpty { "קול" } }) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** A new voice becomes the alert sound, unless "random" is on (then it simply joins the mix). */
    private fun onVoiceAdded(voice: Voice) {
        if (SoundSettings.get(this) != SoundChoice.Random) SoundSettings.set(this, SoundChoice.One(voice.id))
        refresh()
        toast("נוסף הקול של ${voice.name} 🗣")
        SoundPlayer.playVoice(this, voice)
    }

    private fun recordNewVoice() {
        askVoiceName("🎙 של מי הקול?", "") { name ->
            pendingRecordName = name
            if (granted(Manifest.permission.RECORD_AUDIO)) startRecording()
            else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startRecording() {
        val name = pendingRecordName ?: return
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
            .setTitle("🎙 מקליט את $name…")
            .setMessage("דברו עכשיו. עד ${SoundPlayer.MAX_MS / 1000} שניות.\nלמשל: \"זומבי! לברוח מפה!\"")
            .setCancelable(false)
            .setPositiveButton("⏹ עצור ושמור") { _, _ -> finishRecording(temp, name) }
            .setNegativeButton(R.string.cancel) { _, _ -> cancelRecording() }
            .show()
        rec.setOnInfoListener { _, what, _ ->
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                dialog.dismiss()
                finishRecording(temp, name)
            }
        }
    }

    private fun finishRecording(temp: File, name: String) {
        val rec = recorder ?: return
        recorder = null
        pendingRecordName = null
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
        val voice = runCatching { VoiceLibrary.add(this, name, temp.inputStream()) }.getOrNull()
        temp.delete()
        if (voice == null) toast("לא הצלחתי לשמור את ההקלטה") else onVoiceAdded(voice)
    }

    private fun cancelRecording() {
        val rec = recorder ?: return
        recorder = null
        runCatching { rec.stop() }
        rec.release()
        File(cacheDir, "recording_tmp.m4a").delete()
    }

    /** An audio file from the phone, or a voice message shared from WhatsApp and the like. */
    private fun importVoice(uri: Uri) {
        val displayName = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
        // WhatsApp voice messages are called like PTT-20261218-WA0003.opus: no useful name there.
        val default = displayName?.substringBeforeLast('.')
            ?.takeUnless { it.startsWith("PTT-") || it.startsWith("AUD-") || it.isBlank() } ?: ""
        askVoiceName("🗣 של מי הקול?", default) { name ->
            io.execute {
                val result = runCatching {
                    val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException("no stream")
                    VoiceLibrary.add(this, name, input)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    result.onSuccess { onVoiceAdded(it) }.onFailure {
                        toast(if (it is VoiceLibrary.TooBigException) "הקובץ גדול מדי (עד 30MB)" else "לא הצלחתי לקרוא את הקובץ")
                    }
                }
            }
        }
    }

    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        // A place shared from Google Maps / Waze arrives as text with a link.
        if (intent.type?.startsWith("text/") == true) {
            val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_TEXT)).joinToString("\n")
            if (text.isBlank()) toast("לא מצאתי קישור במה ששותף") else addPlaceFromText(text)
            return
        }
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (uri == null) toast("לא מצאתי קובץ שמע במה ששותף") else importVoice(uri)
    }

    private fun confirmDeleteVoice(voice: Voice) {
        AlertDialog.Builder(this)
            .setMessage("למחוק את הקול של \"${voice.name}\"?")
            .setPositiveButton(R.string.delete) { _, _ ->
                SoundPlayer.stop()
                VoiceLibrary.remove(this, voice.id)
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun renderVoices() {
        voicesBox.removeAllViews()
        val voices = VoiceLibrary.list(this)
        if (voices.isEmpty()) {
            voicesBox.addView(TextView(this).apply {
                text = "עדיין אין קולות. הקליטו חברים או משפחה, או שתפו לכאן הודעה קולית מוואטסאפ."
                setTextColor(color(R.color.zombie_dim))
            })
            return
        }
        voices.forEach { voice ->
            val row = rowCard("🗣", voice.name, null, null)
            row.addView(circleButton(R.drawable.ic_play, R.drawable.circle_green, "השמע") {
                SoundPlayer.playVoice(this, voice)
            })
            row.addView(circleButton(R.drawable.ic_trash, R.drawable.circle_red, "מחק") { confirmDeleteVoice(voice) })
            voicesBox.addView(row)
        }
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
        val active = enabled && permsOk
        status.text = when {
            active -> getString(R.string.status_on)
            enabled -> "חסרה הרשאת מיקום \"כל הזמן\""
            else -> getString(R.string.status_off)
        }
        status.setTextColor(color(if (active) R.color.zombie_green else R.color.zombie_dim))
        statusCard.setBackgroundResource(if (active) R.drawable.card_glow else R.drawable.card_off)
        statusIcon.alpha = if (active) 1f else 0.35f
        enabledSwitch.setOnCheckedChangeListener(null)
        enabledSwitch.isChecked = enabled
        enabledSwitch.setOnCheckedChangeListener { _, on ->
            if (on != PlaceStore.isEnabled(this)) {
                // onResume refreshes the switch after the permission screens
                if (on) enable() else disable()
            }
        }
        toggle.setText(if (enabled) R.string.btn_disable else R.string.btn_enable)
        soundLabel.text = "הצליל הנוכחי:  " + SoundSettings.label(this)
        renderVoices()
        renderPlaces()
    }

    private fun color(res: Int) = ContextCompat.getColor(this, res)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** A dark rounded card row: [emoji] [title / subtitle] [buttons…] (right to left). */
    private fun rowCard(emoji: String, title: String, subtitle: String?, onClick: (() -> Unit)?): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.card)
            minimumHeight = dp(64)
            setPadding(dp(14), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            if (onClick != null) setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = emoji
            textSize = 26f
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(12) }
        })
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(context).apply {
                text = title
                setTextColor(color(R.color.zombie_text))
                textSize = 16f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            if (subtitle != null) addView(TextView(context).apply {
                text = subtitle
                setTextColor(color(R.color.zombie_dim))
                textSize = 13f
            })
        })
        return row
    }

    private fun circleButton(icon: Int, bg: Int, desc: String, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon)
        setBackgroundResource(bg)
        contentDescription = desc
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun renderPlaces() {
        placesBox.removeAllViews()
        val places = PlaceStore.places(this)
        if (places.isEmpty()) {
            placesBox.addView(TextView(this).apply {
                text = "אין מקומות. הוסיפו מקום למטה."
                setTextColor(color(R.color.zombie_dim))
            })
            return
        }
        places.forEach { place ->
            val row = rowCard("📍", place.name, "רדיוס ${place.radius.toInt()} מ׳ · לחצו לפתיחה במפה") { openMap(place) }
            row.addView(circleButton(R.drawable.ic_trash, R.drawable.circle_red, "מחק") { confirmDelete(place) })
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
