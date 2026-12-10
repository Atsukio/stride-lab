package com.atsukio.runningcoach.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StanceAnnotationTest {
    private val runner = SyntheticRearRunner(dropLeftDeg = 6.0, dropRightDeg = 6.0, kneeInLeftDeg = 5.0, kneeInRightDeg = 5.0)
    private val track = runner.track(12.0)
    private val metrics = (GaitAnalyzer.analyze(track, 175.0) as GaitResult.Success).metrics

    @Test
    fun theCardAgreesWithTheHeadlineFigures() {
        val frontal = metrics.frontal!!
        val cleaned = PoseCleaner.clean(track)
        val annotations = metrics.contactFrames.indices.mapNotNull { i ->
            val frame = StanceAnnotation.frameFor(metrics, i) ?: return@mapNotNull null
            StanceAnnotation.at(cleaned, frame, frontal.leftContacts[i])
        }
        assertTrue(annotations.size > 20)
        val left = annotations.filter { it.left }
        val right = annotations.filter { !it.left }
        assertEquals(frontal.pelvicDropLeftDeg!!, left.map { it.dropDeg }.median()!!, 1.5)
        assertEquals(frontal.pelvicDropRightDeg!!, right.map { it.dropDeg }.median()!!, 1.5)
        assertEquals(frontal.kneeInwardLeftDeg!!, left.map { it.kneeInwardDeg }.median()!!, 1.5)
        assertEquals(frontal.kneeInwardRightDeg!!, right.map { it.kneeInwardDeg }.median()!!, 1.5)
    }

    @Test
    fun aKneeOutsideTheLineReadsNegative() {
        val outside = SyntheticRearRunner(kneeInLeftDeg = -5.0, kneeInRightDeg = -5.0).track(12.0)
        val m = (GaitAnalyzer.analyze(outside, 175.0) as GaitResult.Success).metrics
        assertTrue(m.frontal!!.kneeInwardLeftDeg!! < 0)
        val frame = StanceAnnotation.frameFor(m, 10)!!
        val a = StanceAnnotation.at(PoseCleaner.clean(outside), frame, m.frontal!!.leftContacts[10])
        assertNotNull(a)
        assertTrue(a!!.kneeInwardDeg < 0)
    }

    @Test
    fun theLastLandingUsesTheTypicalStep() {
        val last = metrics.contactFrames.lastIndex
        val start = metrics.contactFrames[last]
        val steps = metrics.contactFrames.zipWithNext { a, b -> (b - a).toDouble() }.median()!!
        assertEquals(start + 0.35 * steps, StanceAnnotation.frameFor(metrics, last)!!.toDouble(), 1.0)
    }

    @Test
    fun noFrameBeyondTheLastLanding() {
        assertEquals(null, StanceAnnotation.frameFor(metrics, metrics.contactFrames.size))
    }
}
