package com.atsukio.runningcoach.data

import com.atsukio.runningcoach.analysis.FramePose
import com.atsukio.runningcoach.analysis.Landmark
import com.atsukio.runningcoach.analysis.PoseTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SessionRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun repo() = SessionRepository(folder.root)

    private fun session(id: String, createdAt: Long, speed: Double? = 10.0) = Session(
        id = id, createdAt = createdAt, speedKmh = speed, runnerHeightCm = 170.0,
        fps = 30f, playbackFps = 30f, videoWidth = 720, videoHeight = 1280,
    )

    private fun sessionFile(id: String) = File(folder.root, "sessions/$id/session.json")

    @Test
    fun saveAndGetRoundTrip() {
        val repo = repo()
        repo.save(session("a", 1))
        assertEquals(10.0, repo.get("a")?.speedKmh ?: 0.0, 0.0)
        assertNull(repo.get("missing"))
        assertFalse(File(folder.root, "sessions/a").listFiles().orEmpty().any { it.name.endsWith(".tmp") })
    }

    @Test
    fun listIsNewestFirstAndSkipsCorruptFiles() {
        val repo = repo()
        repo.save(session("old", 1))
        repo.save(session("new", 3))
        repo.save(session("mid", 2))
        sessionFile("bad").also { it.parentFile.mkdirs() }.writeText("{ not json")
        assertEquals(listOf("new", "mid", "old"), repo.list().map { it.id })
    }

    @Test
    fun cacheSeesSavesDeletesAndOtherInstances() {
        val repo = repo()
        repo.save(session("a", 1, speed = 8.0))
        assertEquals(8.0, repo.get("a")?.speedKmh ?: 0.0, 0.0)
        // Another instance writes the same clip: the first must not return the old figures.
        SessionRepository(folder.root).save(session("a", 1, speed = 12.0))
        assertEquals(12.0, repo.get("a")?.speedKmh ?: 0.0, 0.0)
        repo.delete("a")
        assertNull(repo.get("a"))
        assertTrue(repo.list().isEmpty())
    }

    @Test
    fun cacheDropsAFileThatBecomesCorrupt() {
        val repo = repo()
        repo.save(session("a", 1))
        assertNotNull(repo.get("a"))
        sessionFile("a").writeText("{ broken, and a different length")
        assertNull(repo.get("a"))
    }

    @Test
    fun poseRoundTripKeepsNullFrames() {
        val repo = repo()
        val frame = FramePose(
            FloatArray(Landmark.COUNT) { it * 0.01f },
            FloatArray(Landmark.COUNT) { it * 0.02f },
            FloatArray(Landmark.COUNT) { 0.9f },
        )
        repo.savePose("a", PoseTrack(60f, 720, 1280, listOf(frame, null, frame)))
        val loaded = repo.loadPose("a")!!
        assertEquals(3, loaded.frames.size)
        assertNull(loaded.frames[1])
        assertEquals(frame.x[5], loaded.frames[2]!!.x[5], 0f)
        assertEquals(60f, loaded.fps, 0f)
    }

    @Test
    fun truncatedPoseFileReadsAsNoPoses() {
        val repo = repo()
        val frame = FramePose(FloatArray(Landmark.COUNT), FloatArray(Landmark.COUNT), FloatArray(Landmark.COUNT))
        repo.savePose("a", PoseTrack(30f, 10, 10, listOf(frame, frame)))
        val file = File(folder.root, "sessions/a/pose.bin")
        file.writeBytes(file.readBytes().copyOf(40))
        assertNull(repo.loadPose("a"))
    }

    @Test
    fun runsSaveSafelyAndListNewestFirst() {
        val repo = repo()
        repo.saveRun(WholeRun(id = "r1", startedAt = 1))
        repo.saveRun(WholeRun(id = "r2", startedAt = 2))
        repo.saveRun(WholeRun(id = "r1", startedAt = 1, endedAt = 5))
        assertEquals(listOf("r2", "r1"), repo.listRuns().map { it.id })
        assertEquals(5L, repo.getRun("r1")?.endedAt)
        assertFalse(File(folder.root, "runs").listFiles().orEmpty().any { it.name.endsWith(".tmp") })
    }

    @Test
    fun readingAVideoPathDoesNotCreateTheFolder() {
        val repo = repo()
        assertFalse(repo.hasVideo("gone"))
        repo.existingVideoFile("gone")
        assertFalse(File(folder.root, "sessions/gone").exists())
        repo.videoFile("new")
        assertTrue(File(folder.root, "sessions/new").isDirectory)
    }

    @Test
    fun deleteAbandonedKeepsFinishedSessions() {
        val repo = repo()
        repo.save(session("kept", 1))
        repo.videoFile("abandoned")
        repo.deleteAbandoned(-1_000L) // cutoff in the future, so a just-made folder counts as old
        assertTrue(File(folder.root, "sessions/kept").exists())
        assertFalse(File(folder.root, "sessions/abandoned").exists())
    }
}
