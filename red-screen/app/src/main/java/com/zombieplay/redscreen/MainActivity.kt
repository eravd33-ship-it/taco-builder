package com.zombieplay.redscreen

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.time.DayOfWeek

class MainActivity : Activity() {
    private lateinit var store: Store
    private val main = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, 15_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        setContentView(R.layout.activity_main)
        findViewById<Button>(R.id.power).setOnClickListener {
            store.switchedOff = !store.switchedOff
            store.log(if (store.switchedOff) "האפליקציה כובתה בכפתור" else "האפליקציה הודלקה בכפתור")
            if (!store.switchedOff) store.resume()
            changed()
        }
        findViewById<Button>(R.id.army).setOnClickListener {
            store.army = !store.army
            store.log(if (store.army) "מצב צבא הופעל" else "מצב צבא כובה")
            // Coming back from the army means "on", not "still paused from before".
            if (!store.army) store.resume()
            changed()
        }
        findViewById<Button>(R.id.resume).setOnClickListener {
            store.resume()
            changed()
        }
        findViewById<Button>(R.id.openAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.openAppInfo).setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        findViewById<Button>(R.id.allowCalls).setOnClickListener { askForCalls() }
        findViewById<Button>(R.id.addHours).setOnClickListener { addHours() }
        findViewById<Button>(R.id.addChannel).setOnClickListener { addChannel() }
        findViewById<Button>(R.id.addTask).setOnClickListener { addTask() }
        findViewById<Button>(R.id.checklist).setOnClickListener { startActivity(Intent(this, ChecklistActivity::class.java)) }
        if (savedInstanceState == null) openedFor(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openedFor(intent)
    }

    private fun openedFor(intent: Intent) {
        if (intent.getBooleanExtra(ADD_TASK, false)) addTask()
    }

    override fun onResume() {
        super.onResume()
        tick.run()
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(tick)
    }

    private fun changed() {
        WatchService.refresh()
        render()
    }

    private fun render() {
        val on = serviceEnabled()
        val off = store.offReason()
        val calls = CallWatcher.hasPermission(this)

        val (title, detail, color) = when {
            !on -> Triple("עוד לא מופעל", "צריך לאשר פעם אחת בהגדרות הטלפון.", R.color.red_soft)
            off == Off.SWITCHED_OFF -> Triple("כבויה", "האפליקציה לא תעשה כלום עד שתדליק אותה.", R.color.amber)
            off == Off.ARMY -> Triple("מצב צבא", "האפליקציה כבויה עד שתדליק אותה.", R.color.amber)
            off == Off.HOURS -> Triple("כבוי לפי השעות", "חוזר לפעול לבד בסוף השעות שקבעת.", R.color.amber)
            off == Off.IMPORTANT -> Triple("מושהה עד ${clock(store.importantUntil)}", "לחצת \"משהו חשוב\".", R.color.amber)
            off == Off.TASK_DONE -> Triple("פתוח עד ${clock(store.freeUntil)}", "סיימת משימה. תיהנה.\n${shortsLine()}", R.color.green)
            off == Off.TROUBLE -> Triple("כבוי עד ${clock(store.troubleUntil)}", "הייתה תקלה, אז האפליקציה כיבתה את עצמה.", R.color.amber)
            else -> Triple("פועל", (if (store.channels.isEmpty()) "טיקטוק נעצר מיד." else "טיקטוק והערוצים שחסמת נעצרים מיד.") + "\n" + shortsLine(), R.color.green)
        }
        findViewById<TextView>(R.id.status).apply {
            text = title
            setTextColor(getColor(color))
        }
        findViewById<TextView>(R.id.statusDetail).text = detail
        findViewById<Button>(R.id.power).setText(if (store.switchedOff) R.string.power_on else R.string.power_off)
        show(R.id.power, on)
        show(R.id.resume, on && off in setOf(Off.IMPORTANT, Off.TROUBLE, Off.TASK_DONE))
        show(R.id.setup, !on || !calls)
        show(R.id.setupService, !on)
        show(R.id.setupCalls, on && !calls)

        findViewById<Button>(R.id.army).apply {
            setText(if (store.army) R.string.army_turn_off else R.string.army_turn_on)
            setBackgroundResource(if (store.army) R.drawable.btn_army_on else R.drawable.btn_dark)
            setTextColor(getColor(if (store.army) R.color.dark else R.color.text))
        }
        findViewById<TextView>(R.id.armyHint).setText(if (store.army) R.string.army_hint_on else R.string.army_hint_off)

        val hours = store.hours
        fill(R.id.hours, hours.map { h -> "${dayNames(h.days)}\n${time(h.startMin)} עד ${time(h.endMin)}" to { confirmDelete("למחוק את השעות האלה?") { store.hours -= h } } })
        fill(R.id.channels, store.channels.map { c -> c to { confirmDelete("להפסיק לחסום את הערוץ $c?") { store.channels -= c } } })
        val tasks = store.tasks
        fill(R.id.tasks, tasks.sortedBy { it.done }.map { t ->
            val steps = if (t.steps.isEmpty()) "" else "\n${t.steps.count { it.done }} מתוך ${t.steps.size} שלבים"
            (if (t.done) "✓ ${t.title}" else t.title + steps) to { taskMenu(t) }
        })
    }

    private fun shortsLine(): String {
        val now = System.currentTimeMillis()
        val shorts = store.shorts
        return when {
            store.testing -> "מצב בדיקה: שורטס נעצרים מיד, עד ${clock(store.testUntil)}."
            ShortsRule.inBreak(shorts, now) -> "שורטס בהפסקה עד ${clock(shorts.breakUntil)}."
            else -> "שורטס: נשארו ${(ShortsRule.left(shorts, now) + Rules.MINUTE - 1) / Rules.MINUTE} דקות, ואז הפסקה של 6 שעות."
        }
    }

    private fun fill(id: Int, rows: List<Pair<String, () -> Unit>>) {
        val box = findViewById<LinearLayout>(id)
        box.removeAllViews()
        rows.forEach { (text, tap) ->
            val row = layoutInflater.inflate(R.layout.item_row, box, false) as TextView
            row.text = text
            row.setOnClickListener { tap() }
            box.addView(row)
        }
    }

    private fun show(id: Int, visible: Boolean) {
        findViewById<View>(id).visibility = if (visible) View.VISIBLE else View.GONE
    }

    // --- setup ---

    private fun serviceEnabled(): Boolean {
        if (WatchService.isRunning) return true
        val me = ComponentName(this, WatchService::class.java)
        return Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun askForCalls() = requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 1)

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (permissions.isNotEmpty() && !CallWatcher.hasPermission(this) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.READ_PHONE_STATE)
        ) {
            // Refused for good: only the settings page can change it now.
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        changed()
    }

    // --- regular hours ---

    private fun addHours() {
        val chosen = BooleanArray(7)
        AlertDialog.Builder(this)
            .setTitle(R.string.hours_days)
            .setMultiChoiceItems(WEEK.map { "יום " + DAY[it] }.toTypedArray(), chosen) { _, i, on -> chosen[i] = on }
            .setPositiveButton(R.string.next) { _, _ ->
                val days = WEEK.filterIndexed { i, _ -> chosen[i] }.toSet()
                if (days.isEmpty()) return@setPositiveButton
                pickTime(R.string.hours_from, 8 * 60) { from ->
                    pickTime(R.string.hours_to, 17 * 60) { to ->
                        store.hours += OffHours(days, from, to)
                        changed()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun pickTime(title: Int, start: Int, then: (Int) -> Unit) =
        TimePickerDialog(this, { _, h, m -> then(h * 60 + m) }, start / 60, start % 60, true)
            .apply { setTitle(title) }.show()

    // --- tasks ---

    private fun addTask() = ask(R.string.task_add, R.string.task_hint, lines = 4) { text ->
        Tasks.parse(System.currentTimeMillis(), text)?.let { store.tasks += it }
    }

    private fun addChannel() = ask(R.string.channel_add, R.string.channel_hint, lines = 2) { text ->
        store.channels = (store.channels + Channels.parse(text)).distinctBy { Channels.clean(it) }
    }

    private fun ask(title: Int, hint: Int, lines: Int, save: (String) -> Unit) {
        val input = EditText(this).apply {
            setHint(hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = lines
            gravity = Gravity.TOP or Gravity.START
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG_RTL
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) })
            .setPositiveButton(R.string.save) { _, _ ->
                save(input.text.toString())
                changed()
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
            .apply { window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE) }
            .show()
        input.requestFocus()
    }

    private fun taskMenu(t: Task) {
        val b = AlertDialog.Builder(this).setTitle(t.title)
            .setNegativeButton(R.string.delete) { _, _ ->
                store.tasks = store.tasks.filter { it.id != t.id }
                changed()
            }
            .setNeutralButton(R.string.cancel, null)
        if (t.done) {
            b.setPositiveButton(R.string.task_again) { _, _ -> store.tasks = Tasks.reopen(store.tasks, t.id); changed() }
        } else {
            if (t.steps.isNotEmpty()) b.setMessage(t.steps.joinToString("\n") { (if (it.done) "✓ " else "• ") + it.text })
            b.setPositiveButton(R.string.task_done) { _, _ -> store.tasks = Tasks.finish(store.tasks, t.id); changed() }
        }
        b.show()
    }

    private fun confirmDelete(question: String, delete: () -> Unit) {
        AlertDialog.Builder(this).setMessage(question)
            .setPositiveButton(R.string.delete) { _, _ -> delete(); changed() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun time(min: Int) = "%02d:%02d".format(java.util.Locale.ROOT, min / 60, min % 60)
    private fun dayNames(days: Set<DayOfWeek>) =
        if (days.size == 7) "כל יום" else "ימים " + WEEK.filter { it in days }.joinToString(", ") { DAY.getValue(it) }

    companion object {
        const val ADD_TASK = "addTask"
        private val DAY = mapOf(
            DayOfWeek.SUNDAY to "א׳", DayOfWeek.MONDAY to "ב׳", DayOfWeek.TUESDAY to "ג׳", DayOfWeek.WEDNESDAY to "ד׳",
            DayOfWeek.THURSDAY to "ה׳", DayOfWeek.FRIDAY to "ו׳", DayOfWeek.SATURDAY to "שבת",
        )
        private val WEEK = DAY.keys.toList()
    }
}
