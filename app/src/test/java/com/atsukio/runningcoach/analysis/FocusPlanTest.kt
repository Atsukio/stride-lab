package com.atsukio.runningcoach.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusPlanTest {
    private val day = 24L * 60 * 60 * 1000

    private fun metrics(overstrideCm: Double, ratio: Double) = GaitMetrics(
        cadenceSpm = 170.0, overstrideCm = overstrideCm, overstrideLegRatio = ratio, shinAngleDeg = 5.0,
        kneeFlexionAtContactDeg = 15.0, peakStanceKneeFlexionDeg = 40.0, verticalOscillationCm = 7.0,
        trunkLeanDeg = 6.0, elbowAngleDeg = 85.0, overstrideAsymmetryCm = 3.0, stepCount = 20, contactFrames = emptyList(),
    )

    private val plan = FocusPlan(topic = "Overstriding", cue = "Land under your hips.", drill = "A-skips", startedAt = 1_000 * day)

    @Test
    fun startsFromTheMainFocus() {
        val focus = Coach.mainFocus(Coach.review(metrics(35.0, 0.40), 10.0))!!
        val started = FocusPlan.from(focus, now = 5)
        assertEquals(focus.topic, started.topic)
        assertEquals(focus.cue, started.cue)
        assertEquals(3, started.weeks)
    }

    @Test
    fun countsDaysAndOnlyClipsAfterTheStart() {
        val clips = listOf(
            PlanClip(plan.startedAt - day, metrics(35.0, 0.40), 10.0), // before the plan
            PlanClip(plan.startedAt + 3 * day, metrics(33.0, 0.38), 10.0),
        )
        val progress = PlanTracker.progress(plan, plan.startedAt + 8 * day, clips)
        assertEquals(9, progress.day)
        assertEquals(21, progress.totalDays)
        assertEquals(1, progress.checkIns)
        assertFalse(progress.finished)
        assertNotNull(progress.latest)
        assertEquals(FeedbackStatus.IMPROVE, progress.latest!!.status)
    }

    @Test
    fun finishesWhenTheTopicIsInRange() {
        val clips = listOf(PlanClip(plan.startedAt + 10 * day, metrics(8.0, 0.09), 10.0))
        val progress = PlanTracker.progress(plan, plan.startedAt + 11 * day, clips)
        assertTrue(progress.reachedGoal)
        assertTrue(progress.finished)
    }

    private fun rearMetrics(dropDeg: Double) = GaitMetrics(
        cadenceSpm = 172.0, overstrideCm = null, overstrideLegRatio = null, shinAngleDeg = null,
        kneeFlexionAtContactDeg = null, peakStanceKneeFlexionDeg = null, verticalOscillationCm = null,
        trunkLeanDeg = null, elbowAngleDeg = null, overstrideAsymmetryCm = null, stepCount = 20, contactFrames = emptyList(),
        view = CameraView.REAR,
        frontal = FrontalMetrics(
            pelvicDropDeg = dropDeg, pelvicDropLeftDeg = dropDeg, pelvicDropRightDeg = dropDeg,
            kneeInwardDeg = 3.0, kneeInwardLeftDeg = 3.0, kneeInwardRightDeg = 3.0, stepWidthCm = 8.0, trunkSwayDeg = 3.0,
        ),
    )

    @Test
    fun aNewerClipFromAnotherViewDoesNotHideTheLastCheckIn() {
        val hipPlan = FocusPlan(topic = "Hip drop", startedAt = 1_000 * day)
        val clips = listOf(
            PlanClip(hipPlan.startedAt + 2 * day, rearMetrics(4.0), 10.0),
            // Side-on: can't measure hip drop, so it isn't a check-in for this plan.
            PlanClip(hipPlan.startedAt + 4 * day, metrics(8.0, 0.09), 10.0),
        )
        val progress = PlanTracker.progress(hipPlan, hipPlan.startedAt + 5 * day, clips)
        assertEquals(1, progress.checkIns)
        assertEquals("Hip drop", progress.latest?.topic)
        assertEquals(FeedbackStatus.GOOD, progress.latest!!.status)
        assertTrue(progress.reachedGoal)
    }

    @Test
    fun aTopicBothViewsMeasureCountsEveryClip() {
        val cadencePlan = FocusPlan(topic = "Cadence", startedAt = 1_000 * day)
        val clips = listOf(
            PlanClip(cadencePlan.startedAt + 2 * day, metrics(8.0, 0.09), 10.0),
            PlanClip(cadencePlan.startedAt + 4 * day, rearMetrics(4.0), 10.0),
        )
        val progress = PlanTracker.progress(cadencePlan, cadencePlan.startedAt + 5 * day, clips)
        assertEquals(2, progress.checkIns)
        assertEquals("Cadence", progress.latest?.topic)
        assertEquals("172", progress.latest!!.value.filter { it.isDigit() }.take(3))
    }

    @Test
    fun finishesWhenTheTimeIsUp() {
        val progress = PlanTracker.progress(plan, plan.startedAt + 22 * day, emptyList())
        assertTrue(progress.timeIsUp)
        assertTrue(progress.finished)
        assertNull(progress.latest)
        assertEquals(21, progress.day)
    }
}
