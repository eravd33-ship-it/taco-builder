package com.zombieplay.redscreen

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import java.lang.ref.WeakReference

/** The red screen. Always closable: by a call, by "something important", by leaving, or by breaking. */
class RedActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var store: Store
    private lateinit var watchdog: Watchdog
    private var shorts = false
    private val callPoll = object : Runnable {
        override fun run() {
            if (CallWatcher.isCallActive(this@RedActivity)) leave("שיחה (בדיקה חוזרת)") else main.postDelayed(this, 400)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        watchdog = Watchdog(this)
        current = WeakReference(this)
        shorts = intent.getStringExtra(KIND) == Targets.Kind.SHORTS.name
        if (store.offReason(shorts) != null || CallWatcher.isCallActive(this)) {
            finishAndRemoveTask()
            return
        }
        setContentView(R.layout.activity_red)
        // First, so that it works even if something below fails.
        findViewById<Button>(R.id.important).setOnClickListener { important() }
        findViewById<Button>(R.id.exit).setOnClickListener { goHome() }
        findViewById<TextView>(R.id.reason).text = when (intent.getStringExtra(KIND)) {
            Targets.Kind.TIKTOK.name -> getString(R.string.red_tiktok)
            Targets.Kind.STORE.name -> getString(R.string.red_store)
            Targets.Kind.CHANNEL.name -> getString(R.string.red_channel, intent.getStringExtra(CHANNEL).orEmpty())
            else -> if (store.testing) getString(R.string.red_test) else getString(R.string.red_shorts, clock(store.shorts.breakUntil))
        }
        showTask()
    }

    override fun onStart() {
        super.onStart()
        if (isFinishing) return
        isShowing = true
        lastShown = SystemClock.uptimeMillis()
        WatchService.onRedShown()
        watchdog.start()
        callPoll.run()
        breakOnPurpose()
    }

    override fun onStop() {
        super.onStop()
        gone()
        // Gone from view for any reason (Home, a call, WhatsApp, screen off): do not wait around.
        if (!isChangingConfigurations && !isFinishing) finishAndRemoveTask()
    }

    /** Called as soon as the screen closes; onStop alone can come seconds later. */
    private fun gone() {
        main.removeCallbacksAndMessages(null)
        watchdog.stop()
        if (!isShowing) return
        isShowing = false
        WatchService.onRedGone()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = goHome()

    private fun showTask() {
        val task = Tasks.current(store.tasks)
        val title = findViewById<TextView>(R.id.taskTitle)
        val label = findViewById<TextView>(R.id.taskLabel)
        val steps = findViewById<LinearLayout>(R.id.steps)
        val done = findViewById<Button>(R.id.done)
        steps.removeAllViews()
        if (task == null) {
            label.setText(R.string.task_none_label)
            title.setText(R.string.task_none)
            done.setText(R.string.task_add)
            done.setOnClickListener {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.ADD_TASK, true))
            }
            return
        }
        label.setText(if (task.started) R.string.task_continue else R.string.task_yours)
        title.text = task.title
        done.setText(R.string.task_done)
        task.steps.forEachIndexed { i, step ->
            val box = layoutInflater.inflate(R.layout.item_step, steps, false) as CheckBox
            box.text = step.text
            box.isChecked = step.done
            box.setOnCheckedChangeListener { _, on ->
                store.tasks = Tasks.tick(store.tasks, task.id, i, on)
            }
            steps.addView(box)
        }
        done.setOnClickListener {
            store.tasks = Tasks.finish(store.tasks, task.id)
            store.freeUntil = System.currentTimeMillis() + Rules.FREE_MS
            WatchService.checkAt(store.freeUntil)
            // Shorts stay closed until the break is over, so there is nothing to go back to.
            if (shorts) goHome("המשימה הושלמה") else leave("המשימה הושלמה")
        }
    }

    private fun important() {
        try {
            store.importantUntil = System.currentTimeMillis() + Rules.IMPORTANT_MS
            WatchService.checkAt(store.importantUntil)
        } finally {
            leave("משהו חשוב, מושהה לשעה")
        }
    }

    private fun goHome(why: String = "יציאה, המשימה נשמרה") {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        leave(why)
    }

    private fun leave(why: String) {
        if (isFinishing) return
        // Out of sight at once, without waiting for the app below to draw itself.
        window.decorView.visibility = View.GONE
        finishAndRemoveTask()
        gone()
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        store.log("המסך האדום נסגר: $why")
    }

    /** The checklist's crash test: once, three seconds after the screen opens. */
    private fun breakOnPurpose() {
        val how = store.selfTest ?: return
        store.selfTest = null
        main.postDelayed({
            if (how == "hang") while (true) Thread.sleep(1000)
            throw IllegalStateException("בדיקת קריסה יזומה")
        }, 3000)
    }

    companion object {
        const val KIND = "kind"
        const val CHANNEL = "channel"
        private var current = WeakReference<RedActivity>(null)

        var isShowing = false
            private set
        var lastShown = 0L
            private set

        fun close(why: String) {
            current.get()?.leave(why)
        }
    }
}
