package com.zombieplay.redscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.TUESDAY
import java.time.LocalDateTime

class RulesTest {
    private val now = 1_800_000_000_000L
    private val sunday = LocalDateTime.of(2026, 12, 27, 12, 0) // a Sunday

    private fun at(day: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, day, h, m)
    private fun off(s: Switches, t: Long = now) = Rules.offReason(s, t, sunday)

    @Test fun onByDefault() = assertNull(off(Switches()))

    @Test fun armyHasNoEnd() {
        val s = Switches(army = true)
        assertEquals(Off.ARMY, off(s))
        assertEquals(Off.ARMY, off(s, now + 400L * 24 * 60 * Rules.MINUTE))
    }

    @Test fun importantLastsAnHour() {
        val s = Switches(importantUntil = now + Rules.IMPORTANT_MS)
        assertEquals(Off.IMPORTANT, off(s))
        assertEquals(Off.IMPORTANT, off(s, now + 59 * Rules.MINUTE))
        assertNull(off(s, now + 60 * Rules.MINUTE))
    }

    @Test fun clockMovedBack() {
        val s = Switches(importantUntil = now + Rules.IMPORTANT_MS)
        assertEquals("a small correction keeps the pause", Off.IMPORTANT, off(s, now - 5 * Rules.MINUTE))
        assertNull("a day back must not switch it off for a day", off(s, now - 24 * 60 * Rules.MINUTE))
    }

    @Test fun finishedTaskOpensForAWhile() {
        val s = Switches(freeUntil = now + Rules.FREE_MS)
        assertEquals(Off.TASK_DONE, off(s))
        assertNull(off(s, now + 15 * Rules.MINUTE))
    }

    @Test fun troubleSwitchesOff() = assertEquals(Off.TROUBLE, off(Switches(troubleUntil = now + 1000)))

    @Test fun hoursInOneDay() {
        val h = OffHours(setOf(SUNDAY, MONDAY), 8 * 60, 17 * 60)
        assertFalse(h.contains(at(27, 7, 59)))
        assertTrue(h.contains(at(27, 8)))
        assertTrue(h.contains(at(28, 16, 59)))
        assertFalse(h.contains(at(27, 17)))
        assertFalse(h.contains(at(29, 12)))
        assertEquals(Off.HOURS, off(Switches(hours = listOf(h))))
    }

    @Test fun hoursOverMidnight() {
        val h = OffHours(setOf(SUNDAY), 22 * 60, 6 * 60)
        assertFalse("Saturday night was not chosen", h.contains(at(27, 3)))
        assertTrue(h.contains(at(27, 23)))
        assertTrue("still Sunday's hours", h.contains(at(28, 5, 59)))
        assertFalse(h.contains(at(28, 6)))
        assertFalse(h.contains(at(28, 23)))
    }

    @Test fun sameStartAndEndIsTheWholeDay() {
        val h = OffHours(setOf(TUESDAY), 0, 0)
        assertTrue(h.contains(at(29, 0)))
        assertTrue(h.contains(at(29, 23, 59)))
        assertFalse(h.contains(at(30, 0)))
    }

    @Test fun tasksKeepTheirPlace() {
        var all = listOfNotNull(Tasks.parse(1, "לצלם פתיח"), Tasks.parse(2, "לערוך\n לחתוך \n\nלהוסיף צליל"))
        assertEquals(2, all[1].steps.size)
        assertEquals("לחתוך", all[1].steps[0].text)
        assertEquals(1L, Tasks.current(all)?.id)
        all = Tasks.tick(all, 2, 0, true)
        assertEquals("a started task comes first", 2L, Tasks.current(all)?.id)
        assertEquals(listOf(true, false), all[1].steps.map { it.done })
        all = Tasks.finish(all, 2)
        assertEquals(1L, Tasks.current(all)?.id)
        all = Tasks.finish(all, 1)
        assertNull(Tasks.current(all))
        assertEquals(listOf(false, false), Tasks.reopen(all, 2)[1].steps.map { it.done })
        assertNull(Tasks.parse(3, " \n "))
    }

    @Test fun onlyTheShortsPlayer() {
        assertTrue(Targets.isShortsView("reel_recycler"))
        assertTrue(Targets.isShortsView("reel_player_overlay_v2_root"))
        assertTrue(Targets.isShortsView("reel_watch_pager_view_pager"))
        for (making in listOf("reel_edit_ui_container", "reel_camera_layout", "reel_creation_container", "reel_upload_progressbar", "shorts_camera", "shorts_edit_container")) {
            assertFalse(making, Targets.isShortsView(making))
        }
        assertFalse(Targets.isShortsView("watch_player"))
        assertFalse(Targets.isShortsView("results"))
    }

    @Test fun onlyTiktoksOwnStorePage() {
        assertTrue(Targets.isTiktokListing(listOf("TikTok - Videos, Shop & LIVE", "TikTok Pte. Ltd.")))
        assertTrue(Targets.isTiktokListing(listOf("TikTok Lite\nTikTok Pte. Ltd.\n4.3")))
        assertFalse("an ad", Targets.isTiktokListing(listOf("TikTok")))
        assertFalse("another app that mentions it", Targets.isTiktokListing(listOf("עורך וידאו ל-TikTok", "Edit for TikTok")))
        assertFalse(Targets.isTiktokListing(listOf("TikTok Pte. Ltd.")))
        assertFalse(Targets.isTiktokListing(emptyList()))
    }

    private fun seen(vararg rows: Pair<String, Int>) = rows.map { (t, y) -> Seen(t, y, y + 60) }
    private fun blocked(vararg rows: Pair<String, Int>) = Channels.blocked(seen(*rows), listOf("MrBeast", "ערוץ לדוגמה"), 2400)

    @Test fun blockedChannelsVideoOrPage() {
        assertEquals("MrBeast", blocked("Title" to 900, "\u202AMrBeast\u202C" to 1000, "300M" to 1010, "Subscribe" to 1000))
        assertEquals("MrBeast", blocked("MRBEAST 300M subscribers" to 1000, "Subscribe" to 1000))
        assertEquals("MrBeast", blocked("Subscribe to MrBeast." to 1000))
        assertEquals("MrBeast", blocked("Current setting is to receive all notifications for MrBeast. Tap to change" to 1000))
        assertEquals("the channel's page", "ערוץ לדוגמה", blocked("ערוץ לדוגמה" to 600, "@example • 5 אלף מנויים" to 700, "הרשמה" to 950))
        assertEquals("ערוץ לדוגמה", blocked("ערוץ לדוגמה" to 1000, "הרשמה למינוי" to 1000, "מינויים" to 2300))
        assertEquals("ערוץ לדוגמה", blocked("ערוץ לדוגמה" to 1000, "רשום כמנוי" to 1000))
        assertEquals("ערוץ לדוגמה", blocked("הרשמה לערוץ לדוגמה" to 1000, "ערוץ לדוגמה" to 1000))
    }

    @Test fun mentionedChannelIsNotBlocked() {
        assertNull("another channel's video", blocked("Other" to 1000, "Subscribe" to 1000, "MrBeast" to 1600))
        assertNull("suggested", blocked("Other" to 1000, "Subscribe to Other." to 1000, "Title - Go to channel - MrBeast - 5M views" to 1100))
        assertNull("the list of subscriptions", blocked("Notifications" to 100, "MrBeast" to 300))
        assertNull("just above the tabs", blocked("MrBeast" to 2150, "Subscriptions" to 2300))
        assertNull("just above the tabs", blocked("ערוץ לדוגמה" to 2150, "מינויים, יש תוכן חדש" to 2300))
        assertNull("another channel", blocked("MrBeast 2" to 1000, "Subscribe to MrBeast 2." to 1000))
        assertNull("another channel", blocked("MrBeast Gaming" to 1000, "Subscribe" to 1000))
        assertNull(blocked())
    }

    @Test fun channelNames() {
        assertEquals(listOf("MrBeast", "ערוץ לדוגמה"), Channels.parse(" MrBeast \n\n\u200Fערוץ לדוגמה"))
        assertNull(Channels.blocked(seen("x" to 1, "Subscribe" to 1), emptyList(), 2400))
    }
}
