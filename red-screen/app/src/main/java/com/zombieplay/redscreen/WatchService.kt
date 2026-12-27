package com.zombieplay.redscreen

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.Notification
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * Notices Shorts, TikTok and the blocked channels, counts the hour of Shorts, and opens the red screen. It never taps, closes or changes anything in
 * other apps, and whenever it is not sure it does nothing.
 */
class WatchService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var store: Store
    private var calls: CallWatcher? = null
    private var lastCheck = 0L
    private var gap = CHECK_GAP_MS
    private var lastOpen = -OPEN_GAP_MS
    private var retries = 0

    /** When Shorts were last seen in front, or 0 if something else is there now. In uptime. */
    private var watchedAt = 0L

    /** Time watched that is not on disk yet. */
    private var unsaved = 0L
    private val opened = ArrayDeque<Long>()
    private val check = Runnable { safely { check() } }

    override fun onServiceConnected() {
        store = Store(this)
        instance = this
        safely {
            calls = CallWatcher(this) { safely { onCallChange() } }.also { it.start() }
            listenTo(redScreenOpen = RedActivity.isShowing)
            store.log("השירות פועל")
            queueCheck(500)
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        main.removeCallbacksAndMessages(null)
        safely { calls?.stop() }
        return super.onUnbind(intent)
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent) = safely {
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            // Only the kind of notification is looked at, never its text, and nothing is done to it.
            val kind = (event.parcelableData as? Notification)?.category
            if (kind == Notification.CATEGORY_CALL && RedActivity.isShowing) {
                CallWatcher.callNotified()
                RedActivity.close("שיחה נכנסת (התראה)")
                checkAt(System.currentTimeMillis() + CallWatcher.NOTIFIED_MS)
            }
        } else if (event.packageName?.toString() in Targets.ALL) {
            queueCheck()
        }
    }

    /** At most one check every [gap], and always one after the last event. */
    private fun queueCheck(delay: Long = 0) {
        if (store.offReason(shorts = true) != null) return
        val wait = maxOf(delay, lastCheck + gap - SystemClock.uptimeMillis(), 0)
        main.removeCallbacks(check)
        main.postDelayed(check, wait)
    }

    private fun check() {
        lastCheck = SystemClock.uptimeMillis()
        val before = watchedAt
        watchedAt = 0
        val match = look()
        if (match?.kind == Targets.Kind.SHORTS && !store.shortsBlocked) {
            if (before > 0) unsaved += (lastCheck - before).coerceAtMost(2 * WATCH_TICK_MS)
            if (unsaved >= minOf(SAVE_EVERY_MS, ShortsRule.left(store.shorts, System.currentTimeMillis()))) saveWatched()
            if (!store.shortsBlocked) {
                watchedAt = lastCheck
                gap = maxOf(gap, WATCH_GAP_MS)
                return queueCheck(WATCH_TICK_MS)
            }
        }
        saveWatched()
        if (match != null) open(match)
    }

    private fun saveWatched() {
        if (unsaved == 0L) return
        val was = store.shortsBlocked
        store.shorts = ShortsRule.watched(store.shorts, System.currentTimeMillis(), unsaved)
        unsaved = 0
        if (!was && store.shortsBlocked) store.log("נגמרה השעה של שורטס, מתחילה הפסקה של 6 שעות")
    }

    /** What is in front, if the red screen may stop it now. */
    private fun look(): Targets.Match? {
        if (RedActivity.isShowing || store.offReason(shorts = true) != null || CallWatcher.isCallActive(this)) return null
        if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return null
        if (getSystemService(PowerManager::class.java)?.isInteractive != true) return null
        val root = rootInActiveWindow
        if (root == null) {
            // Happens for a moment while an app opens.
            if (retries++ < 4) queueCheck(300)
            return null
        }
        retries = 0
        val match = Targets.match(root, screen(), store.channels)
        // Reading a big screen takes time, also from the app being read: never spend more than a tenth on it.
        lastScanMs = SystemClock.uptimeMillis() - lastCheck
        gap = (lastScanMs * 10).coerceIn(CHECK_GAP_MS, 3000)
        if (match == null) return null
        val free = store.offReason() != null // After a task. The hour of Shorts and the break go on as usual.
        return when {
            match.kind != Targets.Kind.SHORTS -> match.takeUnless { free }
            match.channel == null || store.shortsBlocked || free -> match
            else -> match.copy(kind = Targets.Kind.CHANNEL) // A blocked channel has no hour.
        }
    }

    private fun open(match: Targets.Match) {
        val now = SystemClock.uptimeMillis()
        if (now - lastOpen < OPEN_GAP_MS) return queueCheck(OPEN_GAP_MS)
        while (opened.isNotEmpty() && now - opened.first() > 20_000) opened.removeFirst()
        if (opened.size >= 8) {
            opened.clear()
            return store.trouble("המסך נפתח שוב ושוב")
        }
        opened += now
        lastOpen = now
        store.log("מסך אדום: ${match.kind} (${match.how})")
        startActivity(
            Intent(this, RedActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                .putExtra(RedActivity.KIND, match.kind.name)
                .putExtra(RedActivity.CHANNEL, match.channel),
        )
        main.postDelayed({
            if (RedActivity.lastShown < now) store.log("המסך האדום לא נפתח (אנדרואיד לא הרשה)")
        }, 3000)
    }

    private fun onCallChange() {
        if (CallWatcher.isCallActive(this)) RedActivity.close("שיחה") else queueCheck(1500)
    }

    /** While the red screen is up: only notifications, to spot a call. Otherwise: only the target apps. */
    private fun listenTo(redScreenOpen: Boolean) {
        val info = serviceInfo ?: return
        if (redScreenOpen) {
            info.eventTypes = AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
            // Older versions of Android ignore a switch to "all apps", so there the calling apps are named.
            info.packageNames = if (Build.VERSION.SDK_INT >= 34) null else (Targets.ALL + CallWatcher.CALL_APPS).toTypedArray()
        } else {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            info.packageNames = Targets.ALL.toTypedArray()
        }
        serviceInfo = info
    }

    private fun screen(): Rect {
        val wm = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= 30) return wm.maximumWindowMetrics.bounds
        @Suppress("DEPRECATION")
        val p = Point().also { wm.defaultDisplay.getRealSize(it) }
        return Rect(0, 0, p.x, p.y)
    }

    /** A mistake here must never reach the user: note it and carry on without a red screen. */
    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Store(this).log("שגיאה ${e.javaClass.simpleName} ${e.stackTrace.firstOrNull()}")
        }
    }

    companion object {
        private const val CHECK_GAP_MS = 400L
        private const val OPEN_GAP_MS = 1500L

        /** While Shorts are watched: how soon a change is noticed, and how often to look when nothing changes. */
        private const val WATCH_GAP_MS = 1500L
        private const val WATCH_TICK_MS = 5000L
        private const val SAVE_EVERY_MS = 10_000L

        private var instance: WatchService? = null
        val isRunning get() = instance != null

        /** For the report. */
        var lastScanMs = 0L
            private set

        fun onRedShown() {
            instance?.run { safely { listenTo(redScreenOpen = true) } }
        }

        fun onRedGone() {
            instance?.run {
                safely {
                    listenTo(redScreenOpen = false)
                    queueCheck(700)
                }
            }
        }

        /** The user changed something (switched on, allowed calls). */
        fun refresh() {
            instance?.run {
                safely {
                    calls?.start()
                    queueCheck(300)
                }
            }
        }

        /** Looks again when a pause runs out, in case Shorts or TikTok is still open. */
        fun checkAt(time: Long) {
            instance?.run {
                main.postDelayed({ safely { queueCheck() } }, maxOf(0, time - System.currentTimeMillis()) + 500)
            }
        }
    }
}
