package com.atsukio.runningcoach.pose

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import kotlin.math.min
import kotlin.random.Random

/** The table-driven [Yuv.toArgb] must give exactly the pixels of the original per-pixel version. */
class YuvFastPathTest {
    /** The conversion as it was before it was sped up, kept here as the reference. */
    private fun reference(frame: YuvFrame, rotation: Int, out: Yuv.Size, pixels: IntArray) {
        fun clamp(x: Int) = if (x < 0) 0 else if (x > 255) 255 else x
        val sideways = rotation == 90 || rotation == 270
        val uprightW = if (sideways) frame.height else frame.width
        val uprightH = if (sideways) frame.width else frame.height
        val lastX = frame.width - 1
        val lastY = frame.height - 1
        var i = 0
        for (oy in 0 until out.height) {
            val v = min(uprightH - 1, ((oy + 0.5f) * uprightH / out.height).toInt())
            for (ox in 0 until out.width) {
                val u = min(uprightW - 1, ((ox + 0.5f) * uprightW / out.width).toInt())
                val sx: Int
                val sy: Int
                when (rotation) {
                    90 -> { sx = v; sy = lastY - u }
                    180 -> { sx = lastX - u; sy = lastY - v }
                    270 -> { sx = lastX - v; sy = u }
                    else -> { sx = u; sy = v }
                }
                val px = frame.left + sx
                val py = frame.top + sy
                val luma = frame.y[py * frame.yRowStride + px * frame.yPixelStride + frame.sampleOffset].toInt() and 0xff
                val c = (py shr 1) * frame.uvRowStride + (px shr 1) * frame.uvPixelStride + frame.sampleOffset
                val cb = (frame.u[c].toInt() and 0xff) - 128
                val cr = (frame.v[c].toInt() and 0xff) - 128
                val l = 298 * (luma - 16) + 128
                val r = clamp((l + 409 * cr) shr 8)
                val g = clamp((l - 100 * cb - 208 * cr) shr 8)
                val b = clamp((l + 516 * cb) shr 8)
                pixels[i++] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    /** A random frame with padded rows, a crop offset and, for [p010], two bytes per sample. */
    private fun frame(random: Random, width: Int, height: Int, uvPixelStride: Int, p010: Boolean): YuvFrame {
        val bytes = if (p010) 2 else 1
        val left = random.nextInt(0, 3) * 2
        val top = random.nextInt(0, 3) * 2
        val yPixelStride = bytes
        val yRowStride = (left + width) * yPixelStride + random.nextInt(0, 9)
        val uvPixel = uvPixelStride * bytes
        val uvRowStride = ((left + width) / 2 + 1) * uvPixel + random.nextInt(0, 9)
        val y = random.nextBytes(yRowStride * (top + height) + bytes)
        val chromaSize = uvRowStride * ((top + height) / 2 + 1) + bytes
        return YuvFrame(
            width, height, y, yRowStride, yPixelStride, random.nextBytes(chromaSize), random.nextBytes(chromaSize),
            uvRowStride, uvPixel, left, top, if (p010) 1 else 0,
        )
    }

    @Test
    fun matchesTheOriginalForEveryRotationAndLayout() {
        val random = Random(42)
        for (rotation in intArrayOf(0, 90, 180, 270)) for (p010 in listOf(false, true)) for (uvStride in intArrayOf(1, 2)) {
            repeat(5) {
                val width = random.nextInt(8, 120) * 2
                val height = random.nextInt(8, 80) * 2
                val f = frame(random, width, height, uvStride, p010)
                for (maxSide in intArrayOf(37, 64, 1000)) {
                    val size = Yuv.uprightSize(width, height, rotation, maxSide)
                    val expected = IntArray(size.width * size.height)
                    val actual = IntArray(size.width * size.height)
                    reference(f, rotation, size, expected)
                    Yuv.toArgb(f, rotation, size, actual)
                    assertArrayEquals("rotation $rotation p010 $p010 uv $uvStride ${width}x$height max $maxSide", expected, actual)
                }
            }
        }
    }
}
