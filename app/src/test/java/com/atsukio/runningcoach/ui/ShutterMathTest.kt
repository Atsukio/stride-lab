package com.atsukio.runningcoach.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShutterMathTest {
    private val ms = 1_000_000L

    @Test
    fun brightRoomGetsTheFullShutterSpeedAtTheSameBrightness() {
        // Auto chose 1/60 s at ISO 100; 1/500 s needs about 8.3 times the ISO.
        val (exposure, iso) = ShutterMath.plan(16_666_666L, 100, 2 * ms, 50, 3200)!!
        assertEquals(2 * ms, exposure)
        assertEquals(833, iso)
    }

    @Test
    fun dimRoomUsesTheFastestShutterTheIsoAllows() {
        // 1/60 s at ISO 1600: ISO tops out at 3200, so 1/120 s is as fast as it can go.
        val (exposure, iso) = ShutterMath.plan(16_666_666L, 1600, 2 * ms, 50, 3200)!!
        assertEquals(8_333_333L, exposure)
        assertEquals(3200, iso)
    }

    @Test
    fun staysOnAutoWhenAutoIsAlreadyFastEnough() {
        assertNull(ShutterMath.plan(1 * ms, 100, 2 * ms, 50, 3200))
    }

    @Test
    fun staysOnAutoWhenTheIsoIsAlreadyAtItsTop() {
        assertNull(ShutterMath.plan(16_666_666L, 3200, 2 * ms, 50, 3200))
    }
}
