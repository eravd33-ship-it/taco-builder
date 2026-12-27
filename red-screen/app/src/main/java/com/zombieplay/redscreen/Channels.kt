package com.zombieplay.redscreen

import java.text.Normalizer
import java.util.Locale

/** A piece of text on the screen and where it is. */
data class Seen(val text: String, val top: Int, val bottom: Int) {
    val middle get() = (top + bottom) / 2
}

/**
 * Finds out whether a YouTube screen belongs to one of the blocked channels: its video or its own page.
 *
 * Both show the channel's name with a subscribe (or bell) button beside or below it. A blocked channel
 * that is only suggested - on the home page, or under someone else's video - has no such button with it.
 */
object Channels {
    private val SUBSCRIBE = Regex("subscri|notification|הרשמה|הירש|להירשם|רשום|נרשמ|מינוי|מנויים|התראות")

    /** The Subscriptions tab at the bottom of YouTube. It is always there and says nothing about the page. */
    private val TAB = listOf("subscriptions", "מינויים")
    private val AFTER_NAME = Regex("""^[\s•·,.\-]*(@|verified|מאומת|\d[\d.,]*\s*(k|m|b|אלף|אלפי|מיליון|א'|מ'|subscri|מנויים)).*""")

    /** Without the invisible direction marks YouTube puts around names, and without upper case. */
    fun clean(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC)
        .replace(Regex("\\p{Cf}"), "").replace(Regex("\\s+"), " ").trim().lowercase(Locale.ROOT)

    fun parse(text: String): List<String> = text.lines()
        .map { it.replace(Regex("\\p{Cf}"), "").trim() }.filter { it.isNotEmpty() }

    fun blocked(seen: List<Seen>, names: List<String>, screenHeight: Int): String? {
        if (names.isEmpty()) return null
        // Shorts show the channel as "@name".
        val all = seen.map { it.copy(text = clean(it.text).removePrefix("@")) }
        val buttons = all.filter { b ->
            b.text.length <= 120 && SUBSCRIBE.containsMatchIn(b.text) && TAB.none { b.text.startsWith(it) }
        }
        if (buttons.isEmpty()) return null
        return names.firstOrNull { name ->
            val n = clean(name).removePrefix("@")
            n.isNotEmpty() && (buttons.any { mentions(it.text, n) } || all.any { owner ->
                isName(owner.text, n) && buttons.any { owner.middle <= it.bottom && it.middle - owner.middle <= screenHeight / 5 }
            })
        }
    }

    /** The name alone, or with the number of subscribers after it. "Name 2" is another channel. */
    private fun isName(text: String, name: String) =
        text == name || (text.startsWith(name) && AFTER_NAME.matches(text.substring(name.length)))

    /** "Subscribe to NAME." */
    private fun mentions(text: String, name: String): Boolean {
        val at = text.indexOf(name)
        if (at < 0) return false
        val before = text.getOrNull(at - 1)
        val after = text.getOrNull(at + name.length)
        return (before != null && (!before.isLetterOrDigit() || before in "למבשה")) && (after == null || after in ".,!")
    }
}
