package com.atsukio.runningcoach.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameMathTest {
    private val rates = listOf(24f, 25f, 29.97f, 30f, 59.94f, 60f, 120f, 240f)

    @Test
    fun frameStartRoundTripsToSameFrame() {
        for (fps in rates) for (f in 0..5000) {
            assertEquals("fps $fps frame $f", f, frameAt(frameStartMs(f, fps), fps))
        }
    }

    @Test
    fun steppingMovesExactlyOneFrame() {
        for (fps in rates) for (f in 0..5000) {
            assertEquals("fps $fps frame $f", frameAt(frameStartMs(f, fps), fps) + 1, frameAt(frameStartMs(f + 1, fps), fps))
        }
    }

    @Test
    fun startIsFrameZero() {
        for (fps in rates) assertEquals(0, frameAt(0, fps))
    }
}
