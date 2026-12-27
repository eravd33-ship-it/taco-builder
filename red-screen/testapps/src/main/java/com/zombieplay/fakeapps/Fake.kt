package com.zombieplay.fakeapps

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Looks like the app it stands in for, as far as an accessibility service can tell. `--es mode` picks the screen. */
class FakeActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var counter: TextView? = null
    private var n = 0

    /** Like a playing video: the screen keeps changing. */
    private val play = object : Runnable {
        override fun run() {
            counter?.text = "${n++}"
            main.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        show(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(intent)
    }

    override fun onResume() {
        super.onResume()
        play.run()
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(play)
    }

    private fun show(intent: Intent) {
        val mode = intent.getStringExtra("mode") ?: "main"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(20, 60, 120))
        }
        fun text(s: String) = TextView(this).apply { text = s; textSize = 22f; setTextColor(Color.WHITE); setPadding(40, 90, 40, 10) }
        fun big(viewId: Int, label: String) = FrameLayout(this).apply {
            id = viewId
            addView(text(label).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        when (mode) {
            "shorts" -> {
                // The channel is written over the video, as in the real app.
                root.addView(big(R.id.reel_recycler, "SHORTS").apply {
                    addView(LinearLayout(context).apply {
                        addView(text("@" + (intent.getStringExtra("channel") ?: "Some Channel")))
                        addView(text("Subscribe"))
                    }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
                }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            }
            "shorts_renamed" -> root.addView(big(R.id.reel_player_new_name, "SHORTS"), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            "shorts_editor" -> root.addView(big(R.id.reel_edit_ui_container, "EDITOR"), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            "video" -> {
                // An ordinary video, with the row of Shorts below it.
                root.addView(big(R.id.watch_player, "VIDEO"), LinearLayout.LayoutParams(MATCH_PARENT, 0, 7f))
                root.addView(LinearLayout(this).apply {
                    addView(text("\u202A" + (intent.getStringExtra("channel") ?: "Some Channel") + "\u202C"))
                    addView(text("1.2M"))
                    addView(text("Subscribe"))
                })
                root.addView(text("Suggested video - 10 minutes - Go to channel - Blocked One - 5M views"))
                root.addView(text("Blocked One"))
                root.addView(big(R.id.reel_shelf, "Shorts row"), LinearLayout.LayoutParams(MATCH_PARENT, 0, 3f))
            }
            "subscriptions" -> {
                root.addView(text("Notifications"))
                root.addView(text("Blocked One"))
                root.addView(View(this), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
                root.addView(text("Another video - 3 minutes - Go to channel - Blocked One"))
                root.addView(text("Blocked One"))
                root.addView(text("Subscriptions"))
            }
            "store_tiktok" -> {
                root.addView(text("TikTok - Videos, Shop & LIVE"))
                root.addView(text("TikTok Pte. Ltd."))
                root.addView(text("Install"))
            }
            "store_other" -> {
                root.addView(text("WhatsApp Messenger"))
                root.addView(text("WhatsApp LLC"))
                root.addView(text("Install"))
                root.addView(text("TikTok"))
            }
            else -> root.addView(text("$packageName $mode"))
        }
        counter = text("0").also { root.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        setContentView(root)
    }
}

/** Posts a message or an incoming call, the way WhatsApp does. */
class FakeNotifier : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val kind = intent.getStringExtra("kind")
        if (kind == "clear") return nm.cancelAll()
        nm.createNotificationChannel(NotificationChannel("loud", "loud", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, FakeActivity::class.java).putExtra("mode", "chat").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        nm.notify(
            if (kind == "call") 2 else 1,
            Notification.Builder(ctx, "loud")
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle(if (kind == "call") "Incoming WhatsApp call" else "WhatsApp message")
                .setContentText("Mom")
                .setCategory(if (kind == "call") Notification.CATEGORY_CALL else Notification.CATEGORY_MESSAGE)
                .setContentIntent(open)
                .build(),
        )
    }
}
