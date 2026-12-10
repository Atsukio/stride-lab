package com.atsukio.runningcoach.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class PoseCleanerTest {
    private val runner = SyntheticRunner()
    private val truth = runner.track(12.0)

    private val leftLeg = intArrayOf(Landmark.LEFT_KNEE, Landmark.LEFT_ANKLE, Landmark.LEFT_HEEL, Landmark.LEFT_FOOT_INDEX)
    private val rightLeg = intArrayOf(Landmark.RIGHT_KNEE, Landmark.RIGHT_ANKLE, Landmark.RIGHT_HEEL, Landmark.RIGHT_FOOT_INDEX)

    /** Applies [change] to a copy of each frame's coordinates. */
    private fun corrupt(change: (frame: Int, x: FloatArray, y: FloatArray) -> Unit): PoseTrack =
        PoseTrack(truth.fps, truth.width, truth.height, truth.frames.mapIndexed { f, pose ->
            pose!!
            val x = pose.x.copyOf()
            val y = pose.y.copyOf()
            change(f, x, y)
            FramePose(x, y, pose.visibility.copyOf())
        })

    /** Largest distance in pixels between a cleaned landmark and where it really was. */
    private fun worstErrorPx(cleaned: PoseTrack, landmark: Int, frames: IntRange = 2 until truth.frames.size - 2): Double =
        frames.maxOf { f ->
            val a = truth.frames[f]!!
            val b = cleaned.frames[f]!!
            hypot(
                ((a.x[landmark] - b.x[landmark]) * truth.width).toDouble(),
                ((a.y[landmark] - b.y[landmark]) * truth.height).toDouble(),
            )
        }

    @Test
    fun cleanTrackIsBarelyChanged() {
        val cleaned = PoseCleaner.clean(truth)
        // Only the light smoothing moves anything: a few pixels where the foot changes direction.
        assertTrue(worstErrorPx(cleaned, Landmark.LEFT_ANKLE) < 12)
        assertTrue(worstErrorPx(cleaned, Landmark.RIGHT_FOOT_INDEX) < 12)
    }

    @Test
    fun singleFrameJumpsAreRemoved() {
        val bad = setOf(100, 101, 250, 400)
        val track = corrupt { f, x, y ->
            if (f in bad) {
                x[Landmark.LEFT_ANKLE] += 0.2f
                y[Landmark.LEFT_ANKLE] -= 0.3f
            }
        }
        assertTrue(worstErrorPx(PoseCleaner.clean(track), Landmark.LEFT_ANKLE) < 15)
    }

    @Test
    fun onlyShortFlickersAreKept() {
        val labels = BooleanArray(40) { it in 5..7 || it == 12 || it in 20..39 }
        val kept = PoseCleaner.flickers(labels, maxLength = 4)
        // The two short runs are flickers; the long run from 20 is a stretch the detector is trusted with.
        assertEquals((0 until 40).filter { it in 5..7 || it == 12 }, (0 until 40).filter { kept[it] })
        // A flicker within a long swapped stretch is a flicker too.
        val inside = BooleanArray(30) { it !in 10..11 }
        assertEquals(listOf(10, 11), (0 until 30).filter { PoseCleaner.flickers(inside, 4)[it] })
    }

    @Test
    fun legLabelsUndoAFlickerBurst() {
        // Two feet passing each other at constant speed; the labels flicker for three frames just after they cross.
        val n = 40
        val names = intArrayOf(
            Landmark.LEFT_HIP, Landmark.LEFT_KNEE, Landmark.LEFT_ANKLE, Landmark.LEFT_HEEL, Landmark.LEFT_FOOT_INDEX,
            Landmark.RIGHT_HIP, Landmark.RIGHT_KNEE, Landmark.RIGHT_ANKLE, Landmark.RIGHT_HEEL, Landmark.RIGHT_FOOT_INDEX,
        )
        val xs = Array(Landmark.COUNT) { DoubleArray(n) }
        val ys = Array(Landmark.COUNT) { DoubleArray(n) }
        for (f in 0 until n) for ((j, i) in names.withIndex()) {
            val left = j < 5
            xs[i][f] = if (left) 100.0 + 6 * f else 340.0 - 6 * f
            ys[i][f] = 100.0 + 40 * (j % 5)
        }
        val burst = 22..24
        for (f in burst) for (j in 0 until 5) {
            val a = names[j]
            val b = names[j + 5]
            xs[a][f] = xs[b][f].also { xs[b][f] = xs[a][f] }
        }
        val swapped = PoseCleaner.legLabels(xs, ys, 0, n - 1, switchCost = 20.0)
        assertEquals(burst.toList(), (0 until n).filter { swapped[it] })
    }

    @Test
    fun swappedLegsAreSwappedBack() {
        val swapped = (200..260) + (500..503)
        val track = corrupt { f, x, y ->
            if (f in swapped) for (k in leftLeg.indices) {
                val a = leftLeg[k]
                val b = rightLeg[k]
                x[a] = x[b].also { x[b] = x[a] }
                y[a] = y[b].also { y[b] = y[a] }
            }
        }
        val cleaned = PoseCleaner.clean(track)
        // Away from the moments the two feet pass each other, every frame is back on the right leg.
        assertTrue(worstErrorPx(cleaned, Landmark.LEFT_ANKLE) < 15)
        assertTrue(worstErrorPx(cleaned, Landmark.RIGHT_HEEL) < 15)
    }

    @Test
    fun analysisSurvivesDetectorMistakes() {
        val track = corrupt { f, x, y ->
            if (f % 97 == 0) x[Landmark.RIGHT_ANKLE] += 0.25f
            if (f in 300..340) for (k in leftLeg.indices) {
                val a = leftLeg[k]
                val b = rightLeg[k]
                x[a] = x[b].also { x[b] = x[a] }
                y[a] = y[b].also { y[b] = y[a] }
            }
        }
        val clean = (GaitAnalyzer.analyze(truth, 175.0) as GaitResult.Success).metrics
        val noisy = (GaitAnalyzer.analyze(track, 175.0) as GaitResult.Success).metrics
        assertEquals(clean.cadenceSpm!!, noisy.cadenceSpm!!, 1.0)
        assertTrue(abs(clean.overstrideCm!! - noisy.overstrideCm!!) < 2)
    }
}
