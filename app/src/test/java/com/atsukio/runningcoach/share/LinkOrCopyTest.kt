package com.atsukio.runningcoach.share

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class LinkOrCopyTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun source(): File = temp.newFile("video.mp4").apply { writeBytes(ByteArray(1000) { it.toByte() }) }

    @Test
    fun linksWhenTheLinkWorks() {
        val src = source()
        val shared = temp.newFolder("shared")
        var linked = 0
        val dest = ResultSharer.linkOrCopy(src, File(shared, "clip.mp4")) { from, to ->
            linked++
            Files.createLink(File(to).toPath(), File(from).toPath())
        }
        assertEquals(1, linked)
        assertArrayEquals(src.readBytes(), dest.readBytes())
    }

    @Test
    fun copiesWhenTheLinkIsRefused() {
        val src = source()
        val shared = temp.newFolder("shared")
        val dest = ResultSharer.linkOrCopy(src, File(shared, "clip.mp4")) { _, _ -> throw RuntimeException("EXDEV") }
        assertArrayEquals(src.readBytes(), dest.readBytes())
    }

    @Test
    fun clearingTheSharedFolderKeepsTheClip() {
        val src = source()
        val shared = temp.newFolder("shared")
        ResultSharer.linkOrCopy(src, File(shared, "clip.mp4")) { from, to ->
            Files.createLink(File(to).toPath(), File(from).toPath())
        }
        shared.deleteRecursively()
        assertTrue(src.exists())
        assertEquals(1000L, src.length())
    }

    @Test
    fun replacesALeftoverFile() {
        val src = source()
        val shared = temp.newFolder("shared")
        val stale = File(shared, "clip.mp4").apply { writeText("old") }
        val dest = ResultSharer.linkOrCopy(src, stale) { _, _ -> throw RuntimeException("refused") }
        assertArrayEquals(src.readBytes(), dest.readBytes())
    }
}
