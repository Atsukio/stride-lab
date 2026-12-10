package com.atsukio.runningcoach.share

import com.atsukio.runningcoach.analysis.FramePose
import com.atsukio.runningcoach.pose.FrameTiming
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayVideoExporterTest {
    /** A pose whose x is the file frame it came from, so a lookup shows which frame it landed on. */
    private fun poseFor(fileIndex: Int) =
        FramePose(FloatArray(33) { fileIndex.toFloat() }, FloatArray(33) { 0.5f }, FloatArray(33) { 1f })

    @Test
    fun steadyClipMapsOneToOne() {
        val fps = 60f
        for (i in 0 until 600) {
            assertEquals(i, OverlayVideoExporter.poseIndexAt(i * 1_000_000L / 60, fps))
        }
    }

    @Test
    fun variableRateClipFindsEachFramesOwnPose() {
        // 2 s at 60 fps, then 2 s at 30 fps (dim light), then 2 s at 60 fps again.
        val times = mutableListOf<Long>()
        var t = 0L
        repeat(120) { times += t; t += 16_667 }
        repeat(60) { times += t; t += 33_333 }
        repeat(120) { times += t; t += 16_667 }
        val regular = FrameTiming.regularise(times.indices.map { poseFor(it) }, times.toLongArray())!!

        times.forEachIndexed { fileIndex, us ->
            val poseIndex = OverlayVideoExporter.poseIndexAt(us, regular.fps)
            assertEquals("file frame $fileIndex", fileIndex.toFloat(), regular.frames[poseIndex]!!.x[0])
        }
        // Counting by file position would lag behind by the frames the slow stretch skipped.
        val last = times.lastIndex
        assertEquals(true, OverlayVideoExporter.poseIndexAt(times[last], regular.fps) > last)
    }
}
