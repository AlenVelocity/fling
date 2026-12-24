package dev.fling.app.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The list of what was caught, on a disk that anything may happen to. */
class CatchBookTest {
    @get:Rule val disk = TemporaryFolder()
    private val files by lazy { disk.newFolder("pulled") }
    private val list by lazy { File(disk.root, "caught.json") }
    private val book by lazy { CatchBook(files, list) }
    private val day = 24 * 60 * 60 * 1000L

    private fun file(path: String, size: Int = 4) = File(files, path).apply {
        parentFile!!.mkdirs()
        writeBytes(ByteArray(size))
    }

    private fun noted(path: String, at: Long, size: Long = 4) = Noted("ALEN-PC", at, path = path, name = path.substringAfter('/'), mime = "image/png", size = size)

    @Test
    fun `it is all there the next time`() {
        file("1-0/a \u00e4.png")
        val all = listOf(
            noted("1-0/a \u00e4.png", 30).copy(lent = true),
            Noted("Mac", 20, words = "Two\nlines \u201cand\u201d more"),
            Noted("Mac", 10, words = "https://example.com/a?b=c", link = true),
        )
        book.write(all)
        assertEquals(all, CatchBook(files, list).read(now = 40))
    }

    @Test
    fun `nothing, and nonsense, is nothing`() {
        assertEquals(emptyList<Noted>(), book.read(0))
        list.writeText("[{\"from\":")
        assertEquals(emptyList<Noted>(), book.read(0))
    }

    @Test
    fun `what is gone, cut short or too old is not offered`() {
        file("1-0/whole.png")
        file("1-0/short.png", 3)
        book.write(listOf(noted("1-0/whole.png", 5 * day), noted("1-0/short.png", 5 * day), noted("1-0/gone.png", 5 * day), Noted("Mac", day, words = "old")))
        assertEquals(listOf("whole.png"), book.read(now = 6 * day).map { it.name })
        assertEquals(emptyList<Noted>(), book.read(now = 8 * day + 1))
    }

    @Test
    fun `each file goes by itself after three days`() {
        val now = 10 * day
        val old = file("1-0/old.png").apply { setLastModified(now - 3 * day) }
        val alone = file("2-0/alone.png").apply { setLastModified(now - 4 * day) }
        val young = file("1-0/young.png").apply { setLastModified(now - 2 * day) }
        book.sweep(now)
        assertFalse(old.exists())
        assertFalse(alone.exists())
        assertFalse("nothing was left in it", alone.parentFile!!.exists())
        assertTrue(young.exists())
        assertTrue(files.exists())
    }

    @Test
    fun `putting one down leaves what came with it`() {
        val a = file("1-0/a.png")
        val b = file("1-0/b.png")
        book.delete("1-0/a.png")
        assertFalse(a.exists())
        assertTrue(b.exists())
        book.delete("1-0/b.png")
        assertFalse(b.parentFile!!.exists())
        assertTrue(files.exists())
    }
}
