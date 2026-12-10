package com.atsukio.runningcoach.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GhostAlignerTest {
    private fun contactsOf(track: PoseTrack): List<Int> =
        (GaitAnalyzer.analyze(track, 175.0) as GaitResult.Success).metrics.contactFrames

    @Test
    fun anEarlierClipOfTheSameRunnerLandsOnTopOfTheCurrentOne() {
        val track = SyntheticRunner().track(12.0)
        val contacts = contactsOf(track)
        val ghost = GhostAligner.create(track, contacts, track, contacts)
        assertNotNull(ghost)
        val frame = contacts[2] + 3
        val pose = ghost!!.frameAt(frame)!!
        val cur = track.frames[frame]!!
        assertEquals(cur.x[Landmark.LEFT_ANKLE], pose.x[Landmark.LEFT_ANKLE], 0.01f)
        assertEquals(cur.y[Landmark.RIGHT_ANKLE], pose.y[Landmark.RIGHT_ANKLE], 0.01f)
    }

    @Test
    fun aLongerStrideShowsUpAsAFootFurtherForward() {
        val current = SyntheticRunner(landingAheadPx = 30.0).track(12.0)
        val earlier = SyntheticRunner(landingAheadPx = 110.0).track(12.0)
        val ghost = GhostAligner.create(current, contactsOf(current), earlier, contactsOf(earlier))!!
        val contacts = contactsOf(current)
        val frame = contacts[3]
        val pose = ghost.frameAt(frame)!!
        val cur = current.frames[frame]!!
        // The foot that has just landed is the lower heel; its ankle is further ahead in the earlier clip.
        val heel = if (cur.y[Landmark.LEFT_HEEL] >= cur.y[Landmark.RIGHT_HEEL]) Landmark.LEFT_ANKLE else Landmark.RIGHT_ANKLE
        assertTrue(pose.x[heel] > cur.x[heel] + 0.01f)
    }

    @Test
    fun anEarlierClipFacingTheOtherWayIsMirrored() {
        val current = SyntheticRunner(facingRight = true).track(12.0)
        val earlier = SyntheticRunner(facingRight = false).track(12.0)
        val ghost = GhostAligner.create(current, contactsOf(current), earlier, contactsOf(earlier))!!
        val frame = contactsOf(current)[2] + 2
        val pose = ghost.frameAt(frame)!!
        val hipX = (pose.x[Landmark.LEFT_HIP] + pose.x[Landmark.RIGHT_HIP]) / 2
        assertTrue("nose should be in front of the hips", pose.x[Landmark.NOSE] > hipX)
    }

    private fun rear(track: PoseTrack): GaitMetrics = (GaitAnalyzer.analyze(track, 175.0) as GaitResult.Success).metrics

    /** The same track with the nose moved sideways, so [GhostAligner.facing] reads it as facing that way. */
    private fun noseShifted(track: PoseTrack, dx: Float) = PoseTrack(
        track.fps, track.width, track.height,
        track.frames.map { pose ->
            pose?.let { p -> FramePose(p.x.copyOf().also { it[Landmark.NOSE] += dx }, p.y, p.visibility) }
        },
    )

    @Test
    fun aRearClipIsNeverMirroredWhenMirroringIsOff() {
        val base = SyntheticRearRunner().track(12.0)
        val contacts = rear(base).contactFrames
        val current = noseShifted(base, 0.05f)
        val earlier = noseShifted(base, -0.05f)
        val frame = contacts[2] + 3

        // The nose can't tell which way a runner seen from behind faces, so a stray reading would flip the ghost.
        val flipped = GhostAligner.create(current, contacts, earlier, contacts)!!.frameAt(frame)!!
        assertTrue(flipped.x[Landmark.LEFT_HIP] > flipped.x[Landmark.RIGHT_HIP])

        val pose = GhostAligner.create(current, contacts, earlier, contacts, allowMirror = false)!!.frameAt(frame)!!
        assertTrue("left hip should stay on the left", pose.x[Landmark.LEFT_HIP] < pose.x[Landmark.RIGHT_HIP])
    }

    @Test
    fun aRearGhostStandsOnTheSameFootAsTheCurrentRunner() {
        val current = SyntheticRearRunner().track(12.0)
        val currentMetrics = rear(current)
        val currentLeft = currentMetrics.frontal!!.leftContacts
        // A shorter earlier clip that starts part-way through a stride, so its first landing is the other foot
        // and it has to loop to cover the current clip.
        val (earlier, earlierMetrics) = (10..80 step 5).asSequence()
            .map { drop -> PoseTrack(current.fps, current.width, current.height, current.frames.drop(drop).take(420)) }
            .map { it to rear(it) }
            .first { (_, m) -> m.frontal!!.leftContacts.first() != currentLeft.first() }
        val ghost = GhostAligner.create(
            current, currentMetrics.contactFrames, earlier, earlierMetrics.contactFrames,
            allowMirror = false, currentLeft = currentLeft, previousLeft = earlierMetrics.frontal!!.leftContacts,
        )!!

        val contacts = currentMetrics.contactFrames
        for (i in 0 until contacts.size - 1) {
            val frame = contacts[i] + 3
            val cur = current.frames.getOrNull(frame) ?: continue
            val pose = ghost.frameAt(frame) ?: continue
            // Just after a landing only the landing foot is on the belt, and it is the lower ankle in the image.
            val curLeftDown = cur.y[Landmark.LEFT_ANKLE] > cur.y[Landmark.RIGHT_ANKLE]
            val ghostLeftDown = pose.y[Landmark.LEFT_ANKLE] > pose.y[Landmark.RIGHT_ANKLE]
            assertEquals("landing $i", curLeftDown, ghostLeftDown)
        }
    }

    @Test
    fun givesNoGhostWithoutEnoughLandings() {
        val track = SyntheticRunner().track(12.0)
        assertNull(GhostAligner.create(track, listOf(10, 40), track, contactsOf(track)))
    }
}
