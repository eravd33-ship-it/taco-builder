package com.zombieplay.redscreen

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * The only places the red screen may appear: Shorts, TikTok, TikTok's page in the app store,
 * and the YouTube channels the owner chose.
 */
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

    enum class Kind { SHORTS, TIKTOK, STORE, CHANNEL }

    /** [channel] is the blocked channel, if there is one. Shorts can have one too. */
    data class Match(val kind: Kind, val how: String, val channel: String? = null)

    /** Names of the big views in the last YouTube screen that was not Shorts. Names only, for the report. */
    var lastYoutubeViews: Set<String> = emptySet()
        private set

    // Checked against the resources of the real app (19.17).
    private val SHORTS_VIEWS = listOf("reel_recycler", "reel_player_page_container", "reel_watch_fragment_root", "reel_watch_player")

    /** Decides from the window in front. Anything uncertain is "not a match", so nothing gets blocked by mistake. */
    fun match(root: AccessibilityNodeInfo, screen: Rect, channels: List<String>): Match? {
        val pkg = root.packageName?.toString() ?: return null
        if (pkg !in ALL) return null
        // Split screen or a small window: another app is in view too, so stay away.
        val window = Rect().also { root.getBoundsInScreen(it) }
        if (area(window) < 0.7 * area(screen)) return null
        return when (pkg) {
            in TIKTOK -> Match(Kind.TIKTOK, pkg)
            YOUTUBE -> channel(root, screen, channels).let { c -> shorts(root, screen)?.copy(channel = c?.channel) ?: c }
            else -> tiktokInStore(root, screen)
        }
    }

    private fun shorts(root: AccessibilityNodeInfo, screen: Rect): Match? {
        for (name in SHORTS_VIEWS) {
            val hit = root.findAccessibilityNodeInfosByViewId("$YOUTUBE:id/$name").orEmpty().any { isBig(it, screen) }
            if (hit) return Match(Kind.SHORTS, name)
        }
        // Newer versions of YouTube may rename those, so any big view of the Shorts player counts.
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

    /** Watching only. Making a Short uses reel_edit_, reel_camera_, reel_upload_, shorts_camera_ and so on, and stays open. */
    fun isShortsView(name: String) = SHORTS_PLAYER.any { name.startsWith(it) }

    private val SHORTS_PLAYER = listOf("reel_recycler", "reel_player_", "reel_watch_")

    private fun channel(root: AccessibilityNodeInfo, screen: Rect, channels: List<String>): Match? {
        if (channels.isEmpty()) return null
        return Channels.blocked(texts(root), channels, screen.height())?.let { Match(Kind.CHANNEL, "ערוץ ברשימה", it) }
    }

    private fun tiktokInStore(root: AccessibilityNodeInfo, screen: Rect): Match? {
        val top = screen.top + screen.height() * 45 / 100
        val inTopHalf = texts(root).filter { it.top in screen.top until top }.map { it.text }
        return if (isTiktokListing(inTopHalf)) Match(Kind.STORE, root.packageName.toString()) else null
    }

    /**
     * The visible texts of the window. Walks the tree itself, because the system's search by text
     * skips screens drawn with Compose or Litho, and YouTube and the Play Store use those.
     */
    private fun texts(root: AccessibilityNodeInfo): List<Seen> {
        val found = ArrayList<Seen>()
        val stack = ArrayDeque(listOf(root))
        val r = Rect()
        var budget = 1000
        while (stack.isNotEmpty() && budget-- > 0) {
            val node = stack.removeLast()
            if (!node.isVisibleToUser) continue
            if (!node.isEditable) { // Not what the user is typing in a search box.
                node.getBoundsInScreen(r)
                for (t in listOf(node.text, node.contentDescription)) {
                    if (!t.isNullOrBlank()) found += Seen(t.toString(), r.top, r.bottom)
                }
            }
            for (i in node.childCount - 1 downTo 0) node.getChild(i)?.let { stack += it }
        }
        return found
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
