package dev.fling.app

import dev.fling.app.library.Dye
import dev.fling.app.library.FolderSource
import dev.fling.app.library.dyeOf
import dev.fling.app.library.sendableName
import dev.fling.app.library.sendablePaths
import dev.fling.app.library.walk
import dev.fling.app.library.wrapped
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** What is found in a folder when it is thrown, and the names it goes by. */
class FolderFilesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun make(vararg paths: String) = paths.forEach { path ->
        File(temp.root, path).apply { parentFile!!.mkdirs() }.writeText(path)
    }
    private fun found(source: FolderSource.Storage = FolderSource.Storage("v", "Trip")) = walk(temp.root, source)!!.files.map { it.path }

    @Test
    fun `everything in it is found, folder by folder, but for what is hidden`() {
        make("b.txt", "A.txt", "Day 2/x.jpg", "Day 2/Night/y.jpg", "Day 1/z.jpg", ".nomedia", ".trash/gone.jpg", "Day 1/.hidden")
        File(temp.root, "Empty").mkdirs()
        assertEquals(listOf("A.txt", "b.txt", "Day 1/z.jpg", "Day 2/x.jpg", "Day 2/Night/y.jpg"), found())
    }

    @Test
    fun `Android stays out of a whole storage, and only there`() {
        make("Android/data/x", "Books/y")
        assertEquals(listOf("Books/y"), found(FolderSource.Storage("v", "")))
        assertEquals(listOf("Android/data/x", "Books/y"), found())
    }

    @Test
    fun `a folder that is gone or is no folder cannot be read`() {
        make("a")
        assertNull(walk(File(temp.root, "nothing"), FolderSource.Storage("v", "")))
        assertNull(walk(File(temp.root, "a"), FolderSource.Storage("v", "")))
    }

    @Test
    fun `deeper than the protocol allows counts as shut`() {
        // 32 parts is the most: 31 folders and the file.
        make("d/".repeat(31) + "fits", "d/".repeat(32) + "too deep")
        val walk = walk(temp.root, FolderSource.Storage("v", "Trip"))!!
        assertEquals(1, walk.files.size)
        assertEquals(1, walk.shut)
    }

    @Test
    fun `two photos of one name go by different names`() {
        assertEquals(
            listOf("IMG.jpg", "IMG (2).jpg", "IMG (3).jpg", "note", "note (2)"),
            sendablePaths(listOf("IMG.jpg", "IMG.jpg", "IMG.jpg", "note", "note")),
        )
        // A name that is already taken by the numbering itself.
        assertEquals(listOf("a (2).jpg", "a.jpg", "a (3).jpg"), sendablePaths(listOf("a (2).jpg", "a.jpg", "a.jpg")))
        assertEquals(listOf("1/a", "2/a"), sendablePaths(listOf("1/a", "2/a")))
    }

    @Test
    fun `names that a computer cannot tell apart are told apart here`() {
        assertEquals(listOf("a.JPG", "A (2).jpg"), sendablePaths(listOf("a.JPG", "A.jpg")))
        assertEquals(listOf("12:30.jpg", "12?30 (2).jpg"), sendablePaths(listOf("12:30.jpg", "12?30.jpg")))
        // The same letter written in one piece and in two.
        assertEquals(listOf("é", "é (2)"), sendablePaths(listOf("é", "é")))
    }

    @Test
    fun `every path that is sent keeps the rules of the protocol`() {
        val odd = listOf(
            "a/../b", "./x", "//", "", "ok/夕日 🌅.jpg", "tab\there", " /x",
            "p/".repeat(32) + "p", "n".repeat(1025), "n".repeat(1024),
        )
        val paths = sendablePaths(odd)
        assertEquals(odd.size, paths.size)
        assertEquals(listOf(7, 8), paths.indices.filter { paths[it] == null })
        for (path in paths.filterNotNull()) {
            val parts = path.split('/')
            assertTrue(path, parts.size <= 32 && path.length <= 1024)
            assertTrue(path, parts.none { it.isEmpty() || it == "." || it == ".." })
        }
        assertEquals("ok/夕日 🌅.jpg", paths[4])
        assertEquals("_", sendableName(".."))
    }

    @Test
    fun `the same kind of file always has the same dye`() {
        assertEquals(Dye.Tomato, dyeOf("Night train.PDF"))
        assertEquals(dyeOf("a.zip"), dyeOf("b.zip"))
        assertEquals(Dye.Cream, dyeOf("no ending"))
    }

    @Test
    fun `a name breaks where it can and ends in an ellipsis when it must`() {
        val ten = { it: String -> it.length <= 10 }
        assertEquals(listOf("Lisbon", "budget"), wrapped("Lisbon budget", 4, ten))
        assertEquals(listOf("IMG_2041_", "final"), wrapped("IMG_2041_final", 4, ten))
        assertEquals(listOf("abcdefghij", "klm"), wrapped("abcdefghijklm", 4, ten))
        assertEquals(listOf("one two", "three fou…"), wrapped("one two three four five six", 2, ten))
        // It is never cut through the middle of an emoji, and never hangs.
        assertEquals("🌅🌅🌅", wrapped("🌅🌅🌅", 9) { it.length <= 1 }.joinToString(""))
    }
}
