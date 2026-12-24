package dev.fling.app

import dev.fling.app.library.Access
import dev.fling.app.library.Item
import dev.fling.app.library.Shelf
import dev.fling.app.library.Tab
import dev.fling.app.library.byDay
import dev.fling.app.library.clockLength
import dev.fling.app.library.dayTitle
import dev.fling.app.library.extensionOf
import dev.fling.app.library.inOneRun
import dev.fling.app.library.mediaAccess
import dev.fling.app.library.readAgain
import dev.fling.app.library.spoken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

/** Day headings, order, names and permission states of the picker. */
class PickerLibraryTest {
    @Test
    fun `asking again does not begin the reading again`() {
        assertTrue(readAgain(Access.All, had = null, reading = null, stale = false))
        assertFalse(readAgain(Access.All, had = null, reading = Access.All, stale = false))
        assertFalse(readAgain(Access.All, had = Access.All, reading = null, stale = false))
        // Something has changed since it began, or more is allowed than it began with.
        assertTrue(readAgain(Access.All, had = null, reading = Access.All, stale = true))
        assertTrue(readAgain(Access.All, had = Access.Some, reading = Access.Some, stale = false))
        assertTrue(readAgain(Access.Some, had = Access.Some, reading = null, stale = false))
    }

    private val uk = Locale.UK
    private val today = LocalDate.of(2026, 12, 24) // a Thursday
    private val kolkata = ZoneId.of("Asia/Kolkata")

    private fun photo(name: String, at: LocalDateTime, zone: ZoneId = kolkata) =
        Item("content://$name", Tab.Photos, name, "image/jpeg", 1, at.atZone(zone).toInstant().toEpochMilli())

    @Test
    fun `days have the names people use`() {
        assertEquals("Today", dayTitle(today, today, uk))
        assertEquals("Yesterday", dayTitle(today.minusDays(1), today, uk))
        assertEquals("Tuesday", dayTitle(today.minusDays(2), today, uk))
        assertEquals("Friday", dayTitle(today.minusDays(6), today, uk))
        // Last Thursday must not look like today.
        assertEquals("17 December", dayTitle(today.minusDays(7), today, uk))
        assertEquals("31 December 2025", dayTitle(LocalDate.of(2025, 12, 31), today, uk))
        // A camera with a wrong clock.
        assertEquals("1 January 2031", dayTitle(LocalDate.of(2031, 1, 1), today, uk))
    }

    @Test
    fun `yesterday beats the year on the first of January`() {
        assertEquals("Yesterday", dayTitle(LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 1), uk))
    }

    @Test
    fun `photos are newest first under their day`() {
        val rows = byDay(
            listOf(
                photo("old", LocalDateTime.of(2026, 12, 12, 9, 0)),
                photo("morning", LocalDateTime.of(2026, 12, 24, 0, 1)),
                photo("lastNight", LocalDateTime.of(2026, 12, 23, 23, 59)),
                photo("noon", LocalDateTime.of(2026, 12, 24, 12, 0)),
            ),
            today, kolkata, uk,
        )
        assertEquals(
            listOf("# Today", "noon", "morning", "# Yesterday", "lastNight", "# 12 December", "old"),
            rows.map { if (it is Shelf.Day) "# ${it.title}" else (it as Shelf.Cell).print.name },
        )
        assertEquals("keys are unique", rows.size, rows.map { it.key }.toSet().size)
    }

    @Test
    fun `a burst taken in one moment keeps its order`() {
        val moment = LocalDateTime.of(2026, 12, 24, 12, 0)
        val burst = listOf("a", "b", "c").map { photo(it, moment) }
        assertEquals(inOneRun(burst), inOneRun(burst.reversed()))
    }

    @Test
    fun `lengths and extensions`() {
        assertEquals("0:00", clockLength(0))
        assertEquals("0:07", clockLength(7_400))
        assertEquals("1:00", clockLength(59_600))
        assertEquals("1:02:05", clockLength(3_725_000))
        assertEquals("PDF", extensionOf("Q3 report.final.pdf"))
        assertEquals("File", extensionOf("LICENSE"))
        assertEquals("File", extensionOf(".nomedia"))
        assertEquals("File", extensionOf("notes.from yesterday"))
        assertEquals("File", extensionOf("archive."))
    }

    @Test
    fun `talkback hears what a thing is`() {
        val at = LocalDateTime.of(2026, 12, 12, 14, 32)
        assertEquals("Photo, 12 December 2026, 14:32", spoken(photo("a", at), "1 KB", kolkata, uk))
        assertEquals("Video, 0:42 long, 12 December 2026, 14:32", spoken(photo("a", at).copy(tab = Tab.Videos, length = 42_000), "1 KB", kolkata, uk))
        assertEquals("File, a.pdf, 1 KB", spoken(photo("a.pdf", at).copy(tab = Tab.Files), "1 KB", kolkata, uk))
    }

    @Test
    fun `permission from never asked to refused for good`() {
        fun access(all: Boolean = false, some: Boolean = false, explain: Boolean = false, before: Boolean = false) =
            mediaAccess(all, some, explain, before)
        assertEquals(Access.Ask, access())
        assertEquals("refused once", Access.Ask, access(explain = true, before = true))
        assertEquals("refused twice", Access.Refused, access(before = true))
        assertEquals("only these photos", Access.Some, access(some = true, explain = true))
        assertEquals("Android grants both with all", Access.All, access(all = true, some = true))
        assertEquals("allowed later in settings", Access.All, access(all = true, before = true))
    }
}
