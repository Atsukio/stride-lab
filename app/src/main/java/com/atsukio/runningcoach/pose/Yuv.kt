package com.atsukio.runningcoach.pose

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One YUV 4:2:0 frame copied out of a decoder's output image. Android guarantees the U and V planes
 * share a row stride and pixel stride. [left] and [top] are the crop offset into the planes.
 */
internal class YuvFrame(
    val width: Int,
    val height: Int,
    val y: ByteArray,
    val yRowStride: Int,
    val yPixelStride: Int,
    val u: ByteArray,
    val v: ByteArray,
    val uvRowStride: Int,
    val uvPixelStride: Int,
    val left: Int = 0,
    val top: Int = 0,
    /** 1 for 16-bit samples (P010), to read each sample's high byte. */
    val sampleOffset: Int = 0,
)

internal object Yuv {
    data class Size(val width: Int, val height: Int)

    /** Size of the frame once turned upright, shrunk so its long side is at most [maxSide]. */
    fun uprightSize(width: Int, height: Int, rotation: Int, maxSide: Int): Size {
        val sideways = rotation == 90 || rotation == 270
        val w = if (sideways) height else width
        val h = if (sideways) width else height
        val scale = min(1f, maxSide.toFloat() / max(w, h))
        return Size(max(1, (w * scale).roundToInt()), max(1, (h * scale).roundToInt()))
    }

    /**
     * Converts [frame] to ARGB pixels of size [out], rotating it clockwise by [rotation] degrees and
     * scaling in the same pass. Uses BT.601 limited-range colour, which is plenty for pose detection.
     */
    fun toArgb(frame: YuvFrame, rotation: Int, out: Size, pixels: IntArray) {
        val sideways = rotation == 90 || rotation == 270
        val uprightW = if (sideways) frame.height else frame.width
        val uprightH = if (sideways) frame.width else frame.height
        val lastX = frame.width - 1
        val lastY = frame.height - 1
        // Each output pixel's source row depends on only one of the output row or column, and its source
        // column on the other, so every index is worked out once per row and once per column instead of per
        // pixel: this was the slowest step of an analysis (about 40 ms a frame on a Pixel 10 Pro XL).
        val rowY = IntArray(out.height)
        val rowC = IntArray(out.height)
        val colY = IntArray(out.width)
        val colC = IntArray(out.width)
        for (oy in 0 until out.height) {
            val v = min(uprightH - 1, ((oy + 0.5f) * uprightH / out.height).toInt())
            when (rotation) {
                90 -> { rowY[oy] = column(frame, v); rowC[oy] = chromaColumn(frame, v) }
                180 -> { rowY[oy] = row(frame, lastY - v); rowC[oy] = chromaRow(frame, lastY - v) }
                270 -> { rowY[oy] = column(frame, lastX - v); rowC[oy] = chromaColumn(frame, lastX - v) }
                else -> { rowY[oy] = row(frame, v); rowC[oy] = chromaRow(frame, v) }
            }
        }
        for (ox in 0 until out.width) {
            val u = min(uprightW - 1, ((ox + 0.5f) * uprightW / out.width).toInt())
            when (rotation) {
                90 -> { colY[ox] = row(frame, lastY - u); colC[ox] = chromaRow(frame, lastY - u) }
                180 -> { colY[ox] = column(frame, lastX - u); colC[ox] = chromaColumn(frame, lastX - u) }
                270 -> { colY[ox] = row(frame, u); colC[ox] = chromaRow(frame, u) }
                else -> { colY[ox] = column(frame, u); colC[ox] = chromaColumn(frame, u) }
            }
        }
        val y = frame.y
        val cbPlane = frame.u
        val crPlane = frame.v
        var i = 0
        for (oy in 0 until out.height) {
            val ry = rowY[oy]
            val rc = rowC[oy]
            for (ox in 0 until out.width) {
                val luma = y[ry + colY[ox]].toInt() and 0xff
                val c = rc + colC[ox]
                val l = LUMA[luma]
                val cb = cbPlane[c].toInt() and 0xff
                val cr = crPlane[c].toInt() and 0xff
                val r = clamp((l + CR_R[cr]) shr 8)
                val g = clamp((l - CB_G[cb] - CR_G[cr]) shr 8)
                val b = clamp((l + CB_B[cb]) shr 8)
                pixels[i++] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    // Offsets into the planes for a source row or column; a pixel's offset is its row's plus its column's.
    private fun row(f: YuvFrame, sy: Int) = (f.top + sy) * f.yRowStride + f.sampleOffset
    private fun column(f: YuvFrame, sx: Int) = (f.left + sx) * f.yPixelStride
    private fun chromaRow(f: YuvFrame, sy: Int) = ((f.top + sy) shr 1) * f.uvRowStride + f.sampleOffset
    private fun chromaColumn(f: YuvFrame, sx: Int) = ((f.left + sx) shr 1) * f.uvPixelStride

    // BT.601 limited-range terms for every 8-bit value, so the pixel loop only adds and shifts.
    private val LUMA = IntArray(256) { 298 * (it - 16) + 128 }
    private val CR_R = IntArray(256) { 409 * (it - 128) }
    private val CB_G = IntArray(256) { 100 * (it - 128) }
    private val CR_G = IntArray(256) { 208 * (it - 128) }
    private val CB_B = IntArray(256) { 516 * (it - 128) }

    private fun clamp(x: Int) = if (x < 0) 0 else if (x > 255) 255 else x
}
