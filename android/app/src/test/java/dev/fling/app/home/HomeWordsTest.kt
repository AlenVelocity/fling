package dev.fling.app.home

import dev.fling.app.Held
import dev.fling.app.Standing
import dev.fling.app.library.FolderSource
import dev.fling.app.library.Item
import dev.fling.app.library.Tab
import dev.fling.app.ui.home.Act
import dev.fling.app.ui.home.Again
import dev.fling.app.ui.home.Facts
import dev.fling.app.ui.home.Thing
import dev.fling.app.ui.home.Third
import dev.fling.app.ui.home.Wanted
import dev.fling.app.ui.home.Why
import dev.fling.app.ui.home.again
import dev.fling.app.ui.home.failedWords
import dev.fling.app.ui.home.front
import dev.fling.app.ui.home.grabWords
import dev.fling.app.ui.home.heading
import dev.fling.app.ui.home.spokenOf
import dev.fling.app.ui.home.statusOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeWordsTest {
    private val photo = Thing.Found(Item("content://1", Tab.Photos, "Lift-off.jpg", "image/jpeg", 2_516_582, 0))
    private val link = Thing.Given("past https://meow.alen.is", Held.Link(1, "https://meow.alen.is", fromPc = true))
    private val text = Thing.Given("past Dinner at 8", Held.Text(2, "Dinner at 8"))
    private val album = Thing.Given("album:1", Held.Folder(3, "Lisbon", 212, 1_200_000_000, FolderSource.Album(emptyList()), isAlbum = true))

    @Test
    fun `home, with one of many in front`() {
        val it = front(Facts(thing = photo, place = 0, count = 2000))
        assertEquals("Lift-off.jpg", it.title)
        assertEquals("2.4 MB", it.note)
        assertEquals(Third.Says("1 of 2,000", counts = true), it.third)
        assertEquals(listOf(Act.Library, Act.Fling, Act.Receive), listOf(it.left, it.main, it.right))
        assertEquals("Fling", it.mainLabel)
    }

    @Test
    fun `alone it is not counted`() = assertEquals(Third.Nothing, front(Facts(thing = photo, count = 1)).third)

    @Test
    fun `a newer Fling is only told to somebody who is doing nothing else`() {
        val told = Third.Does(Act.Update, "Fling 0.3.0 is out")
        val idle = Facts(thing = photo, count = 40, update = "0.3.0")
        assertEquals(told, front(idle).third)
        assertEquals("Fling", front(idle).mainLabel)
        assertEquals(told, front(Facts(update = "0.3.0")).third)
        val others = listOf(
            idle.copy(chosen = 2), idle.copy(pulling = false), idle.copy(reaching = true), idle.copy(hint = true),
            idle.copy(why = Why.Hand), idle.copy(why = Why.Caught, thing = link), idle.copy(why = Why.Sending), Facts(loading = true, update = "0.3.0"),
        )
        for (facts in others) assertNotEquals("$facts", told, front(facts).third)
    }

    @Test
    fun `several that were chosen`() {
        val it = front(Facts(thing = photo, count = 40, chosen = 3))
        assertEquals("3 selected", it.title)
        assertEquals("", it.note)
        assertEquals(Third.Does(Act.Clear), it.third)
        assertEquals("Fling 3", it.mainLabel)
    }

    @Test
    fun `what was picked in the library goes together`() {
        val it = front(Facts(Why.Hand, photo, place = 1, count = 5))
        assertEquals("Fling 5", it.mainLabel)
        assertEquals(Third.Says("2 of 5", counts = true), it.third)
        assertEquals(listOf(Act.PutDown, Act.Fling, Act.Library), listOf(it.left, it.main, it.right))
    }

    @Test
    fun `what was caught is kept in the way that suits it`() {
        assertEquals(Act.Open, front(Facts(Why.Caught, link, count = 1, caughtFrom = "Desk")).main)
        assertEquals("From Desk", front(Facts(Why.Caught, link, count = 1, caughtFrom = "Desk")).note)
        assertEquals("From Desk, 1 of 3", front(Facts(Why.Caught, photo, count = 3, caughtFrom = "Desk")).note)
        assertEquals(Act.Copy, front(Facts(Why.Caught, text, count = 1)).main)
        assertEquals(Act.Save, front(Facts(Why.Caught, photo, count = 1)).main)
        assertEquals(Third.Does(Act.Fling), front(Facts(Why.Caught, photo, count = 1)).third)
    }

    @Test
    fun `trying again does what was wanted, and never sends for somebody who wanted to receive`() {
        for (points in listOf(true, false)) for (front in listOf(emptyList(), listOf("private.jpg"))) {
            for (wanted in listOf(Wanted.Clipboard, Wanted.Grab, Wanted.Answer)) assertNotEquals("$wanted", Again.Throw, wanted.again(front, points))
        }
        assertEquals(Again.Pull, Wanted.Clipboard.again(listOf("a"), points = true))
        assertEquals(Again.Pick, Wanted.Clipboard.again(listOf("a"), points = false))
        assertEquals(Again.Home, Wanted.Grab.again(listOf("a"), points = true))
    }

    @Test
    fun `trying again throws what was to be thrown, and not what stands there now`() {
        val wanted = Wanted.Throw(listOf("a", "b"))
        assertEquals(Again.Throw, wanted.again(listOf("a", "b"), true))
        assertEquals(Again.Home, wanted.again(listOf("newer"), true))
        assertEquals(Again.Home, wanted.again(listOf("a"), true))
        assertEquals(Again.Home, Wanted.Throw(emptyList()).again(emptyList(), true))
        assertEquals("Couldn’t send", failedWords(wanted))
        assertEquals("Couldn’t receive", failedWords(Wanted.Clipboard))
    }

    @Test
    fun `how something large ended is there until it was read, also over the next one`() {
        assertEquals("Flung 212 of 214", front(Facts(thing = photo, count = 3, ended = "Flung 212 of 214")).note)
        assertEquals("Flung 212 of 214", front(Facts(Why.Sending, album, percent = 3, ended = "Flung 212 of 214")).note)
        assertEquals("what is newer comes first", "Copied", front(Facts(thing = photo, notice = "Copied", ended = "Flung 212 of 214")).note)
    }

    @Test
    fun `while it is being written the button waits`() {
        assertTrue(front(Facts(Why.Caught, photo, count = 1, keeping = true)).busy)
        assertFalse(front(Facts(Why.Caught, photo, count = 1)).busy)
        assertFalse("nobody waits for that at home", front(Facts(thing = photo, count = 1, keeping = true)).busy)
    }

    @Test
    fun `sending has one button, whatever else is going on`() {
        val it = front(Facts(Why.Sending, album, count = 1, percent = 41, notice = "Copied", hint = true))
        assertEquals("Lisbon" to "41%", it.title to it.percent)
        assertEquals("Sending", it.note)
        // Another computer has been turned to meanwhile.
        assertEquals("Sending to Desk PC", front(Facts(Why.Sending, album, percent = 41, elsewhere = "Desk PC")).note)
        assertEquals(Third.Bar(41), it.third)
        assertEquals(Act.Stop, it.main)
        assertNull(it.left)
        assertNull(it.right)
    }

    @Test
    fun `an empty pocket has nothing to fling`() {
        val it = front(Facts())
        assertEquals("Nothing here yet", it.title)
        // What helps is the button then, and Receive is where it always is.
        assertEquals(listOf(null, Act.Library, Act.Receive), listOf(it.left, it.main, it.right))
        val shut = front(Facts(shut = true))
        assertEquals(listOf(Act.Library, Act.Allow, Act.Receive), listOf(shut.left, shut.main, shut.right))
        // Nothing is claimed before it has been looked at.
        assertEquals("", front(Facts(loading = true)).title)
    }

    @Test
    fun `the button does not promise a throw that nobody would catch`() {
        for (why in listOf(Why.Recent, Why.Hand)) {
            val asleep = front(Facts(why, photo, count = 3, chosen = 2, asleep = true))
            assertEquals(Act.Again, asleep.main)
            assertEquals("Try again", asleep.mainLabel)
            assertEquals(Act.Add, front(Facts(why, photo, count = 3, asleep = true, alone = true)).main)
        }
        // What is here already can be kept without anybody.
        assertEquals(Act.Save, front(Facts(Why.Caught, photo, count = 1, asleep = true)).main)
    }

    @Test
    fun `pulling and waiting are said where the count is`() {
        assertEquals(Third.Says("Pull for clipboard"), front(Facts(thing = photo, count = 9, pulling = false)).third)
        assertEquals(Third.Says("Release for clipboard"), front(Facts(thing = photo, count = 9, pulling = true)).third)
        assertEquals(Third.Says("Receiving"), front(Facts(thing = photo, count = 9, reaching = true)).third)
    }

    @Test
    fun `what has just happened takes the second line`() = assertEquals("Copied", front(Facts(Why.Caught, text, count = 1, notice = "Copied")).note)

    @Test
    fun `under the computer's name`() {
        assertEquals("Pair", statusOf(null, false))
        assertEquals("Asleep", statusOf(Standing.Asleep, false))
        assertEquals("Landed", statusOf(Standing.Ready, true))
        assertEquals("Sending", statusOf(Standing.Ready, false, going = true))
    }

    @Test
    fun `for somebody who cannot see it`() {
        assertEquals("Photo, Lift-off.jpg, 2.4 MB", spokenOf(photo))
        assertEquals("Album, Lisbon, 212 photos, 1.2 GB".substringBeforeLast(','), spokenOf(album).substringBeforeLast(','))
        assertEquals("Link, meow.alen.is", spokenOf(link))
        assertEquals("Text, Dinner at 8", spokenOf(text))
    }

    @Test
    fun `what is pointed at`() {
        assertEquals("Q3 report.pdf", grabWords("file", " Q3 report.pdf "))
        assertEquals("Window", grabWords("window", ""))
        assertEquals("This screen", grabWords("screen", "Monitor 1"))
        assertEquals("", grabWords(null, null))
    }

    // ---- the header ----

    /** Letters as wide as Gabarito's are on average. */
    private fun wide(text: String) = { size: Float -> text.length * size * .6f }

    @Test
    fun `the two names have the same size and air between them`() {
        val short = heading(300f, wide("ALEN-PC"), wide("Silk"))
        assertEquals(22f, short.size)
        assertTrue(short.explains)

        val long = heading(274f, wide("DESKTOP-7QK2M9A"), wide("Silk"))
        assertTrue("it is smaller", long.size in 18f..21f)
        assertTrue("and whole", wide("DESKTOP-7QK2M9A")(long.size) <= long.room)
        assertFalse(long.explains)

        val longest = heading(230f, wide("DESKTOP-7QK2M9A"), wide("Surface"))
        assertEquals(18f, longest.size)
        assertEquals("24 are left between them", 230 - wide("Surface")(18f) - 24, longest.room, .01f)
    }

    @Test
    fun `without a landing the name has all of it`() = assertEquals(276f, heading(300f, wide("ALEN-PC")) { 0f }.room, .01f)
}
