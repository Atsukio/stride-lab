package com.atsukio.runningcoach.pose

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs

class ThumbnailsTest {
    /** A smooth test picture, upright, as a grey value per pixel. */
    private fun scene(x: Float, y: Float) = (40 + 150 * x * x + 60 * y).toInt().coerceIn(0, 255)

    /** The upright scene stored as a camera would hand it over, turned [rotation] degrees anticlockwise. */
    private fun stored(rotation: Int, uprightW: Int, uprightH: Int): Triple<Int, Int, (Int, Int) -> Int> {
        val sideways = rotation == 90 || rotation == 270
        val w = if (sideways) uprightH else uprightW
        val h = if (sideways) uprightW else uprightH
        val grey = { sx: Int, sy: Int ->
            // Where this stored pixel lands once turned clockwise by [rotation].
            val (ux, uy) = when (rotation) {
                90 -> (h - 1 - sy) to sx
                180 -> (w - 1 - sx) to (h - 1 - sy)
                270 -> sy to (w - 1 - sx)
                else -> sx to sy
            }
            scene(ux / (uprightW - 1f), uy / (uprightH - 1f))
        }
        return Triple(w, h, grey)
    }

    @Test
    fun everyRotationGivesTheSameUprightThumbnail() {
        val upright = Thumbnails.of(1280, 720, 0, 0L) { x, y -> scene(x / 1279f, y / 719f) }
        assertEquals(64, upright.width)
        assertEquals(36, upright.height)
        for (rotation in listOf(90, 180, 270)) {
            val (w, h, grey) = stored(rotation, 1280, 720)
            val thumb = Thumbnails.of(w, h, rotation, 0L, grey)
            assertEquals("width at $rotation", upright.width, thumb.width)
            assertEquals("height at $rotation", upright.height, thumb.height)
            val worst = upright.gray.indices.maxOf { abs((upright.gray[it].toInt() and 0xff) - (thumb.gray[it].toInt() and 0xff)) }
            assertTrue("rotation $rotation differs by $worst", worst <= 2)
        }
    }

    @Test
    fun cameraAndVideoSizesGiveNearlyTheSameThumbnail() {
        // The live camera stream is 1280 px; video frames are shrunk to 720 px before thumbnails are made.
        val camera = Thumbnails.of(1280, 720, 0, 0L) { x, y -> scene(x / 1279f, y / 719f) }
        val video = Thumbnails.of(720, 405, 0, 0L) { x, y -> scene(x / 719f, y / 404f) }
        assertEquals(camera.width, video.width)
        assertEquals(camera.height, video.height)
        assertTrue(LiveAlignment.difference(camera.gray, video.gray) < 4.0)
    }

    @Test
    fun rgbaPlanesAreReadWithTheirStride() {
        val w = 8
        val h = 4
        val rowStride = w * 4 + 16
        val buffer = ByteBuffer.allocate(rowStride * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * rowStride + x * 4
                buffer.put(i, (x * 30).toByte())
                buffer.put(i + 1, (x * 30).toByte())
                buffer.put(i + 2, (x * 30).toByte())
                buffer.put(i + 3, 255.toByte())
            }
        }
        val fromRgba = Thumbnails.ofRgba(buffer, rowStride, 4, w, h, 0, 0L)
        val direct = Thumbnails.of(w, h, 0, 0L) { x, _ -> (x * 30 * 256) shr 8 }
        assertArrayEquals(direct.gray, fromRgba.gray)
    }
}
