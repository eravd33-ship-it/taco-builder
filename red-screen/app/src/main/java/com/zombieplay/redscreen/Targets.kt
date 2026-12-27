package com.zombieplay.redscreen

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** The only places the red screen may appear: Shorts, TikTok, and TikTok's page in the app store. */
object Targets {
    val TIKTOK = setOf(
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill",
        "com.zhiliaoapp.musically.go",
        "com.ss.android.ugc.trill.go",
    )
    const val YOUTUBE = "com.google.android.youtube"
    val STORES = setOf("com.android.vending", "com.sec.android.app.samsungapps")

    /** Everything the service listens to (the same list is in res/xml/watch_service.xml). */
    val ALL = TIKTOK + YOUTUBE + STORES

    enum class Kind { SHORTS, TIKTOK, STORE }

    data class Match(val kind: Kind, val how: String)

    /** Names of the big views in the last YouTube screen that was not Shorts. Names only, for the report. */
    var lastYoutubeViews: Set<String> = emptySet()
        private set

    private val SHORTS_VIEWS = listOf("reel_recycler", "reel_player_page_container", "reel_watch_fragment_root", "reel_watch_player")

    /** Decides from the window in front. Anything uncertain is "not a match", so nothing gets blocked by mistake. */
    fun match(root: AccessibilityNodeInfo, screen: Rect): Match? {
        val pkg = root.packageName?.toString() ?: return null
        if (pkg !in ALL) return null
        // Split screen or a small window: another app is in view too, so stay away.
        val window = Rect().also { root.getBoundsInScreen(it) }
        if (area(window) < 0.7 * area(screen)) return null
        return when (pkg) {
            in TIKTOK -> Match(Kind.TIKTOK, pkg)
            YOUTUBE -> shorts(root, screen)
            else -> tiktokInStore(root, screen)
        }
    }

    private fun shorts(root: AccessibilityNodeInfo, screen: Rect): Match? {
        for (name in SHORTS_VIEWS) {
            val hit = root.findAccessibilityNodeInfosByViewId("$YOUTUBE:id/$name").orEmpty().any { isBig(it, screen) }
            if (hit) return Match(Kind.SHORTS, name)
        }
        // Newer versions of YouTube may rename those. The Shorts player's views all start with "reel",
        // and only the player (not the Shorts row on the home page) fills the screen.
        val seen = LinkedHashSet<String>()
        val queue = ArrayDeque(listOf(root))
        var budget = 300
        while (queue.isNotEmpty() && budget-- > 0) {
            val node = queue.removeFirst()
            val name = node.viewIdResourceName?.substringAfter(":id/", "").orEmpty()
            if (name.isNotEmpty()) {
                if (isShortsView(name)) return Match(Kind.SHORTS, name)
                if (seen.size < 40) seen += name
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                if (isBig(child, screen)) queue += child
            }
        }
        lastYoutubeViews = seen
        return null
    }

    fun isShortsView(name: String) = name.startsWith("reel_") || name.startsWith("shorts_player")

    private fun tiktokInStore(root: AccessibilityNodeInfo, screen: Rect): Match? {
        val top = screen.top + screen.height() * 45 / 100
        val r = Rect()
        val texts = root.findAccessibilityNodeInfosByText("TikTok").orEmpty()
            .filter { it.isVisibleToUser && it.className != "android.widget.EditText" }
            .filter { it.getBoundsInScreen(r); r.top in screen.top until top }
            .flatMap { listOfNotNull(it.text?.toString(), it.contentDescription?.toString()) }
        return if (isTiktokListing(texts)) Match(Kind.STORE, root.packageName.toString()) else null
    }

    /** The app's name and its developer's name together: an ad or a mention of TikTok is not enough. */
    fun isTiktokListing(texts: List<String>): Boolean {
        val developer = texts.any { it.contains("tiktok pte", ignoreCase = true) }
        val name = texts.any { it.trim().startsWith("tiktok", ignoreCase = true) && !it.trim().startsWith("tiktok pte", ignoreCase = true) }
        return developer && name
    }

    private fun isBig(node: AccessibilityNodeInfo, screen: Rect): Boolean {
        if (!node.isVisibleToUser) return false
        val r = Rect().also { node.getBoundsInScreen(it) }
        return r.height() >= screen.height() * 0.6 && r.width() >= screen.width() * 0.5
    }

    private fun area(r: Rect) = r.width().toDouble() * r.height()
}
