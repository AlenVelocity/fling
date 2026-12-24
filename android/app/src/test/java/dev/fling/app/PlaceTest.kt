package dev.fling.app

import dev.fling.app.library.FolderRow
import dev.fling.app.library.Item
import dev.fling.app.library.Place
import dev.fling.app.library.Tab
import dev.fling.app.library.filesPlace
import dev.fling.app.library.find
import dev.fling.app.library.photosPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val PHONE = "external_primary"
private const val CARD = "1a2b-3c4d"

internal fun file(path: String, size: Long = 10, time: Long = 0, volume: String = PHONE, tab: Tab = Tab.Files) = Item(
    "content://$volume/$path", tab, path.substringAfterLast('/'), "application/octet-stream", size, time,
    volume = volume, folder = path.substringBeforeLast('/', ""),
)

internal fun photo(name: String, album: String, time: Long, size: Long = 100) = Item(
    "content://photo/$album/$name", Tab.Photos, name, "image/jpeg", size, time,
    volume = PHONE, folder = "DCIM/$album", album = album, albumName = album,
)

internal fun phone(vararg files: Item, folders: List<String> = emptyList()) =
    filesPlace(files.toList(), folders.map { FolderRow(PHONE, it) }, linkedMapOf(PHONE to "This phone", CARD to "SD card"))

/** Albums, the folder tree and what they add up to. */
class PlaceTest {
    private fun Place.kid(name: String) = kids.single { it.name == name }

    @Test
    fun `albums add up, newest album first and newest photo first`() {
        val photos = photosPlace(
            listOf(photo("a", "Lisbon", 5), photo("b", "Camera", 9, size = 7), photo("c", "Lisbon", 6), photo("d", "Camera", 1, size = -1)),
        )
        assertEquals(listOf("Camera", "Lisbon"), photos.kids.map { it.name })
        assertEquals(listOf("b", "c", "a", "d"), photos.items.map { it.name })
        assertEquals(listOf("c", "a"), photos.kid("Lisbon").items.map { it.name })
        assertEquals(200, photos.kid("Lisbon").size)
        // A size nobody knows is not taken off the others.
        assertEquals(7, photos.kid("Camera").size)
        // The albums show the same photos again and do not count twice.
        assertEquals(4, photos.count)
    }

    @Test
    fun `a photo in no album is only among all photos, and an album without a name gets one`() {
        val photos = photosPlace(listOf(photo("a", "", 1), photo("b", "x", 2).copy(albumName = "")))
        assertEquals(2, photos.count)
        assertEquals(listOf("Photos"), photos.kids.map { it.name })
    }

    @Test
    fun `folders add up through every depth`() {
        val files = phone(
            file("Documents/CV.pdf", 1), file("Documents/Lisbon/Budget.xlsx", 10),
            file("Documents/Lisbon/Tickets/Train.pdf", 100), file("Loose.txt", 1000),
        )
        val documents = files.kid("Documents")
        assertEquals(3, documents.count)
        assertEquals(111, documents.size)
        assertEquals(110, documents.kid("Lisbon").size)
        assertEquals("Documents/Lisbon/Tickets", documents.kid("Lisbon").kid("Tickets").path)
        assertEquals(1, documents.items.size)
    }

    @Test
    fun `hidden folders, hidden files and Android stay out`() {
        val files = phone(
            file("Android/media/com.whatsapp/a.jpg"), file(".thumbnails/b.jpg"), file("Music/.trash/c.mp3"),
            file("Music/.nomedia"), file("Music/d.mp3"), file("Work/Android/e.txt"),
            folders = listOf("Android", "Android/data", ".hidden", "Music/.cache"),
        )
        assertEquals(listOf("Music", "Work"), files.kids.map { it.name }.sorted())
        assertEquals(1, files.kid("Music").count)
        assertTrue(files.kid("Music").kids.isEmpty())
        // Only the one at the top belongs to the apps.
        assertEquals(1, files.kid("Work").count)
        assertEquals(listOf("d.mp3", "e.txt"), files.items.map { it.name }.sorted())
    }

    @Test
    fun `an empty folder is not at the top, but is there last inside another`() {
        val files = phone(file("Documents/Work/a"), folders = listOf("Alarms", "Documents/Old"))
        assertEquals(listOf("Documents"), files.kids.map { it.name })
        assertEquals(listOf("Work", "Old"), files.kid("Documents").kids.map { it.name })
        assertEquals(0, files.kid("Documents").kid("Old").count)
        assertTrue(files.kid("Documents").kid("Old").peek.isEmpty())
    }

    @Test
    fun `folders come by name, whatever the case, and a memory card is one of them`() {
        val files = phone(file("music/a"), file("Alarms/b"), file("Pictures/c"), file("Books/d", volume = CARD))
        assertEquals(listOf("Alarms", "music", "Pictures", "SD card"), files.kids.map { it.name })
        assertEquals(1, files.kid("SD card").kid("Books").count)
        assertTrue(phone().kids.isEmpty())
    }

    @Test
    fun `the newest files leave the photos to their own page, the folders do not`() {
        val files = phone(file("Download/a.pdf", time = 1), file("Download/b.zip", time = 2), file("Download/c.jpg", time = 3, tab = Tab.Photos))
        assertEquals(listOf("b.zip", "a.pdf"), files.items.map { it.name })
        assertEquals(listOf("c.jpg", "b.zip", "a.pdf"), files.kid("Download").items.map { it.name })
    }

    @Test
    fun `three things peek out, from deeper down when there are not enough`() {
        val files = phone(
            file("Trip/a", time = 1), file("Trip/Day 1/b", time = 5), file("Trip/Day 1/c", time = 6), file("Trip/Day 2/d", time = 9),
        )
        assertEquals(listOf("a", "c", "b"), files.kid("Trip").peek.map { it.name })
        assertEquals(9, files.kid("Trip").time)
    }

    @Test
    fun `a folder holds what is under it and not what only starts the same`() {
        val files = phone(file("Work/a"), file("Work 2/b"), file("Work/Deep/c"))
        val work = files.kid("Work")
        assertTrue(work.holds(work.kid("Deep")))
        assertFalse(work.holds(files.kid("Work 2")))
        assertFalse(work.holds(files.kid("Work 2").items.single()))
        assertFalse(work.kid("Deep").holds(work))
        assertFalse(work.holds(file("Work/a", volume = CARD)))
    }

    @Test
    fun `names in any script stay as they are, and places are found again`() {
        val files = phone(file("写真/リスボン/夕日 🌅.jpg"), file("צילומים/א.jpg"))
        assertEquals("リスボン", files.kid("写真").kids.single().name)
        assertEquals(1, files.find("folder:$PHONE:写真/リスボン")!!.count)
        assertNull(files.find("folder:$PHONE:写真/東京"))
    }

    @Test
    fun `twenty thousand photos in four hundred folders are no work`() {
        val many = (0 until 20_000).map {
            file("DCIM/Album ${it % 400}/IMG_$it.jpg", 3, it.toLong(), tab = Tab.Photos).copy(album = "${it % 400}", albumName = "Album ${it % 400}")
        }
        val from = System.nanoTime()
        val photos = photosPlace(many)
        val files = phone(*many.toTypedArray())
        val ms = (System.nanoTime() - from) / 1_000_000
        assertEquals(400, photos.kids.size)
        assertEquals(60_000, files.kid("DCIM").size)
        assertTrue("$ms ms", ms < 3000)
    }
}
