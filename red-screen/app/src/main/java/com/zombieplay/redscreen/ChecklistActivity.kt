package com.zombieplay.redscreen

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** The owner goes over every rule on the phone itself, marks what worked, and copies a report. */
class ChecklistActivity : Activity() {
    private lateinit var store: Store

    private class Check(val title: String, val how: String, val selfTest: String? = null) {
        val id = title.substringBefore('.')
    }

    private val checks = listOf(
        Check("1א. שורטס וטיקטוק נעצרים", "במצב בדיקה פתח שורטס ביוטיוב, ואחר כך את טיקטוק (או את עמוד ההורדה שלו בחנות). בכל אחד מהם צריך להופיע המסך האדום."),
        Check("1ב. כל השאר פתוח", "פתח וואטסאפ, SMS, מפות, מצלמה, וסרטון רגיל ביוטיוב. אסור שהמסך האדום יופיע."),
        Check("1ג. ערוץ שחסמת", "הוסף ערוץ לרשימת הערוצים החסומים ופתח סרטון שלו: המסך האדום מופיע. אחר כך פתח סרטון של ערוץ אחר: הוא לא מופיע."),
        Check("1ד. שעה של שורטס", "סיים את מצב הבדיקה, צפה בשורטס שתי דקות וחזור לאפליקציה. במסך הראשי מספר הדקות שנשארו צריך לרדת."),
        Check("2א. שיחה רגילה", "פתח שורטס, וכשהמסך האדום מופיע בקש ממישהו להתקשר. המסך צריך להיעלם מיד והטלפון לצלצל כרגיל."),
        Check("2ב. שיחת וואטסאפ", "אותו דבר, עם שיחה נכנסת בוואטסאפ."),
        Check("3. הודעת וואטסאפ", "כשהמסך האדום מופיע בקש ממישהו לשלוח הודעה. ההתראה צריכה לקפוץ ולהשמיע צליל כרגיל, ולחיצה עליה פותחת את וואטסאפ."),
        Check("4. משהו חשוב", "במסך האדום לחץ פעם אחת על \"משהו חשוב\". המסך נסגר מיד, ושורטס נשאר פתוח לשעה. כדי להמשיך בבדיקות לחץ \"הפעל עכשיו\" במסך הראשי."),
        Check("5א. מצב צבא", "הפעל מצב צבא ופתח שורטס: אין מסך אדום. כבה אותו ופתח שוב: יש."),
        Check("5ב. שעות קבועות", "הוסף שעות שכוללות את עכשיו ופתח שורטס: אין מסך אדום. מחק אותן ופתח שוב: יש."),
        Check("6. המשימה נשמרת", "הוסף משימה עם שני שלבים. במסך האדום סמן שלב אחד, צא למסך הבית ופתח שורטס שוב. הסימון נשאר."),
        Check("7א. קריסה", "לחץ \"הכן בדיקה\" ופתח שורטס. אחרי 3 שניות האפליקציה קורסת בכוונה. הטלפון צריך להישאר פתוח. אחרי זה האפליקציה כבויה לשעה.", "crash"),
        Check("7ב. תקיעה", "לחץ \"הכן בדיקה\" ופתח שורטס. אחרי 3 שניות המסך נתקע בכוונה, ובתוך כמה שניות נוספות הוא נסגר לבד. בסיום לחץ \"הפעל עכשיו\" במסך הראשי.", "hang"),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        setContentView(R.layout.activity_checklist)
        findViewById<Button>(R.id.testMode).setOnClickListener {
            store.testUntil = if (store.testing) 0 else System.currentTimeMillis() + Rules.TEST_MS
            WatchService.refresh()
            render()
        }
        findViewById<Button>(R.id.copyReport).setOnClickListener {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("דוח", report()))
            Toast.makeText(this, "הדוח הועתק. הדבק אותו בצ'אט עם קלוד.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val box = findViewById<LinearLayout>(R.id.checks)
        box.removeAllViews()
        checks.forEach { c ->
            val card = layoutInflater.inflate(R.layout.item_check, box, false)
            card.findViewById<TextView>(R.id.checkTitle).text = c.title
            card.findViewById<TextView>(R.id.checkHow).text = c.how
            val result = store.checkResult(c.id)
            mark(card.findViewById(R.id.checkOk), result == OK, R.color.green) { set(c, OK, result) }
            mark(card.findViewById(R.id.checkBad), result == BAD, R.color.red_soft) { set(c, BAD, result) }
            card.findViewById<Button>(R.id.checkArm).apply {
                visibility = if (c.selfTest == null) View.GONE else View.VISIBLE
                setText(if (store.selfTest == c.selfTest) R.string.check_armed else R.string.check_arm)
                setOnClickListener {
                    // An earlier test leaves the app off for an hour, so switch it back on first.
                    store.resume()
                    store.selfTest = c.selfTest
                    store.testUntil = System.currentTimeMillis() + Rules.TEST_MS
                    WatchService.refresh()
                    render()
                }
            }
            box.addView(card)
        }
        findViewById<Button>(R.id.testMode).setText(if (store.testing) R.string.test_stop else R.string.test_start)
        val ok = checks.count { store.checkResult(it.id) == OK }
        findViewById<TextView>(R.id.progress).text = "$ok מתוך ${checks.size} עובדים"
    }

    private fun mark(b: Button, on: Boolean, color: Int, tap: () -> Unit) {
        b.setTextColor(getColor(if (on) color else R.color.dim))
        b.alpha = if (on) 1f else 0.75f
        b.setOnClickListener { tap() }
    }

    private fun set(c: Check, value: String, was: String?) {
        store.setCheckResult(c.id, if (was == value) null else value)
        render()
    }

    private fun report() = buildString {
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        appendLine("דוח מסך אדום $version")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL}, אנדרואיד ${Build.VERSION.RELEASE}")
        appendLine("שירות: ${if (WatchService.isRunning) "פועל" else "לא פועל"}, מצב: ${store.offReason() ?: "פעיל"}, הרשאת שיחות: ${if (CallWatcher.hasPermission(this@ChecklistActivity)) "יש" else "אין"}")
        appendLine()
        checks.forEach { appendLine("${store.checkResult(it.id) ?: "לא נבדק"}: ${it.title}") }
        appendLine()
        val now = System.currentTimeMillis()
        appendLine("שורטס: נשארו ${ShortsRule.left(store.shorts, now) / 1000} שניות מתוך שעה, הפסקה: ${if (ShortsRule.inBreak(store.shorts, now)) "כן" else "לא"}, מצב בדיקה: ${if (store.testing) "כן" else "לא"}")
        appendLine("ערוצים חסומים: ${store.channels.size}, זמן סריקה: ${WatchService.lastScanMs} מ\"ש")
        appendLine("חלקי המסך האחרונים ביוטיוב: ${Targets.lastYoutubeViews.joinToString(" ")}")
        appendLine()
        append(store.logText())
    }

    private companion object {
        const val OK = "עבד"
        const val BAD = "לא עבד"
    }
}
