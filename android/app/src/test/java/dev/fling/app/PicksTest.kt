package dev.fling.app

import dev.fling.app.library.FolderSource
import dev.fling.app.library.Picks
import dev.fling.app.library.Place
import dev.fling.app.library.photosPlace
import dev.fling.app.library.source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Picking single things, whole pockets, and leaving some of a pocket out. */
class PicksTest {
    private val photos = photosPlace((1..5).map { photo("L$it", "Lisbon", it.toLong()) } + (1..3).map { photo("C$it", "Cats", 10L + it) })
    private val lisbon = photos.kids.single { it.name == "Lisbon" }
    private val cats = photos.kids.single { it.name == "Cats" }
    private val files = phone(
        file("Documents/a", 1), file("Documents/Lisbon/b", 10),
        file("Documents/Lisbon/Tickets/c", 100), file("Documents/Lisbon/Tickets/d", 100), file("Music/e", 7),
    )
    private fun folder(path: String): Place = files.places().first { it.path == path }
    private fun thing(name: String) = files.items.single { it.name == name }

    private fun Picks.names() = list.map { if (it is Picks.One) it.item.name else (it as Picks.Whole).place.name + it.count }

    @Test
    fun `things are numbered in the order they were picked, and close up`() {
        val (a, b, c) = photos.items
        val picks = Picks().toggle(b).toggle(a).toggle(c)
        assertEquals(listOf(2, 1, 3), listOf(a, b, c).map(picks::number))
        assertEquals(listOf(1, 0, 2), listOf(a, b, c).map(picks.toggle(b)::number))
    }

    @Test
    fun `a whole album is one thing`() {
        val picks = Picks().toggle(cats.items[0]).toggle(lisbon)
        assertEquals(2, picks.things)
        assertEquals(600, picks.size)
        assertEquals(2, picks.number(lisbon))
        assertTrue(picks.has(lisbon.items[3]))
        assertEquals(0, picks.number(lisbon.items[3]))
        assertEquals(listOf("C3"), picks.toggle(lisbon).names())
    }

    @Test
    fun `taking a pocket takes the place of what was picked in it`() {
        val picks = Picks().toggle(lisbon.items[1]).toggle(cats.items[0]).toggle(lisbon.items[2])
        assertEquals(2, picks.within(lisbon))
        assertEquals(listOf("C3", "Lisbon5"), picks.toggle(lisbon).names())
        val deep = Picks().toggle(folder("Documents/Lisbon/Tickets")).toggle(thing("b")).toggle(thing("e"))
        assertEquals(3, deep.within(folder("Documents")))
        assertEquals(listOf("e", "Documents4"), deep.toggle(folder("Documents")).names())
    }

    @Test
    fun `tapping one in a taken pocket leaves it out, and again lets it in`() {
        val one = lisbon.items[0]
        val picks = Picks().toggle(lisbon).toggle(one)
        assertEquals(listOf("Lisbon4"), picks.names())
        assertEquals(400, picks.size)
        assertEquals(4, picks.within(lisbon))
        assertFalse(picks.has(one))
        // The same from the page with all photos, where the album is not in sight.
        assertEquals(listOf("Lisbon5"), picks.toggle(photos.items.single { it.key == one.key }).names())
    }

    @Test
    fun `with everything left out a pocket is no longer picked`() {
        var picks = Picks().toggle(lisbon)
        for (item in lisbon.items) picks = picks.toggle(item)
        assertTrue(picks.isEmpty)
    }

    @Test
    fun `a pocket in a taken pocket is left out as a whole, and one of it can come back`() {
        val tickets = folder("Documents/Lisbon/Tickets")
        val without = Picks().toggle(folder("Documents")).toggle(tickets)
        assertEquals(listOf("Documents2"), without.names())
        assertEquals(11, without.size)
        assertFalse(without.has(tickets))
        assertEquals(0, without.within(tickets))
        assertEquals(1, without.within(folder("Documents/Lisbon")))
        val back = without.toggle(thing("c"))
        assertEquals(listOf("Documents3"), back.names())
        assertEquals(1, back.within(tickets))
        // Half of it is out: the ring takes the other half in, not out.
        assertEquals(listOf("Documents4"), back.toggle(tickets).names())
    }

    @Test
    fun `an empty pocket and a page cannot be taken`() {
        val empty = phone(file("Work/a"), folders = listOf("Work/Old")).kids.single().kids.single()
        assertTrue(Picks().toggle(empty).isEmpty)
        assertTrue(Picks().toggle(photos).isEmpty)
        assertTrue(Picks().toggle(files).isEmpty)
        assertFalse(Picks().has(empty))
    }

    @Test
    fun `drawing picks a run, and drawing back lets go again`() {
        val row = photos.items
        val before = Picks().toggle(row[2])
        // The one in the middle was picked already and keeps its number.
        assertEquals(listOf(2, 3, 1, 4, 5), row.take(5).map(before.run(row, 0, 4)::number))
        assertEquals(listOf(2, 3, 1, 0, 0), row.take(5).map(before.run(row, 0, 1)::number))
        // Upwards they come in the order the finger met them.
        assertEquals(listOf(3, 2, 1), row.take(3).map(Picks().run(row, 2, 0)::number))
    }

    @Test
    fun `a run that begins on a picked one lets go of all it passes`() {
        val row = photos.items
        val all = Picks().run(row, 0, 5)
        assertEquals(listOf(row[0].name, row[4].name, row[5].name), all.run(row, 1, 3).names())
        val whole = Picks().toggle(lisbon)
        assertEquals(listOf("Lisbon2"), whole.run(lisbon.items, 0, 2).names())
        assertEquals(whole, whole.run(emptyList(), 0, 3))
    }

    @Test
    fun `what has gone from the phone is let go`() {
        val picks = Picks().toggle(cats.items[0]).toggle(lisbon).toggle(lisbon.items[0]).toggle(lisbon.items[1])
        // One photo that was left out is deleted, a new one has come, and the cat is gone.
        val now = photosPlace(lisbon.items.drop(1) + photo("L6", "Lisbon", 6))
        assertEquals(listOf("Lisbon4"), picks.refreshed(listOf(now)).names())
        assertTrue(picks.refreshed(listOf(photosPlace(emptyList()))).isEmpty)
    }

    @Test
    fun `an album is thrown as what is in it, a folder as where it is`() {
        val album = Picks().toggle(lisbon).toggle(lisbon.items[0]).list.single() as Picks.Whole
        assertEquals(listOf("L4", "L3", "L2", "L1"), (album.source() as FolderSource.Album).items.map { it.name })

        val all = Picks().toggle(folder("Documents")).list.single() as Picks.Whole
        assertEquals(FolderSource.Storage("external_primary", "Documents"), all.source())
        val some = Picks().toggle(folder("Documents")).toggle(folder("Documents/Lisbon/Tickets")).toggle(thing("a")).list.single() as Picks.Whole
        // Once something is left out it is a list: nothing gets in by coming later or by another name.
        val source = some.source() as FolderSource.Storage
        assertEquals("Documents", source.path)
        val left = folder("Documents").everything().filter { it.name != "a" && !it.folder.endsWith("Tickets") }.toList()
        assertEquals(left, source.only!!.map { it.item })
        assertEquals(left.map { "${it.folder}/${it.name}".removePrefix("Documents/") }, source.only.map { it.path })
        assertEquals(some.count, source.only.size)
    }

    @Test
    fun `drawing over a thousand photos in a taken album keeps up`() {
        val many = photosPlace((0 until 20_000).map { photo("$it", "Camera", it.toLong()) })
        val from = System.nanoTime()
        val picks = Picks().toggle(many.kids.single()).run(many.items, 0, 999)
        val single = Picks().run(many.items, 0, 299)
        val ms = (System.nanoTime() - from) / 1_000_000
        assertEquals(19_000, picks.list.single().count)
        assertEquals(300, single.things)
        assertTrue("$ms ms", ms < 1500)
    }
}
