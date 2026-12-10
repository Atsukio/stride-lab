package com.atsukio.runningcoach.data

import android.content.Context
import com.atsukio.runningcoach.analysis.FramePose
import com.atsukio.runningcoach.analysis.Landmark
import com.atsukio.runningcoach.analysis.PoseTrack
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Bytes kept on the phone for sessions: the videos, and the results and pose data. */
data class StorageUsage(val videoBytes: Long, val otherBytes: Long)

/**
 * Stores each session in app-private storage: `sessions/<id>/` holds the video,
 * the pose track and the results, and `runs/<id>.json` holds whole runs.
 * Nothing is written anywhere else.
 */
class SessionRepository internal constructor(filesDir: File) {
    constructor(context: Context) : this(context.filesDir)

    private val root = File(filesDir, "sessions")
    private val runsRoot = File(filesDir, "runs")
    private val json = Json { ignoreUnknownKeys = true }

    fun newSessionId(): String = UUID.randomUUID().toString()

    /** The video's path, creating the session folder so a recording or import can write to it. */
    fun videoFile(id: String): File = File(dir(id), "video.mp4")

    /** The video's path without creating anything, for reading, so a deleted clip's folder isn't brought back. */
    fun existingVideoFile(id: String): File = File(File(root, id), "video.mp4")

    fun get(id: String): Session? {
        val file = File(File(root, id), SESSION_FILE)
        val key = file.absolutePath
        if (!file.exists()) {
            sessionCache.remove(key)
            return null
        }
        val modified = file.lastModified()
        val length = file.length()
        sessionCache[key]?.let { if (it.modified == modified && it.length == length) return it.session }
        val session = runCatching { json.decodeFromString<Session>(file.readText()) }.getOrNull()
        if (session != null) sessionCache[key] = CachedSession(modified, length, session) else sessionCache.remove(key)
        return session
    }

    fun list(): List<Session> =
        root.listFiles().orEmpty().mapNotNull { get(it.name) }.sortedByDescending { it.createdAt }

    fun save(session: Session) {
        val file = File(dir(session.id), SESSION_FILE)
        writeSafely(file) { it.writeText(json.encodeToString(session)) }
        sessionCache.remove(file.absolutePath)
    }

    /**
     * Writes to a temporary file and renames it over [target], so a crash or a full disk part-way through
     * leaves the old file whole instead of a truncated one that can't be read.
     */
    private fun writeSafely(target: File, write: (File) -> Unit) {
        // One lock for the process: several repository instances share the same temporary file names.
        synchronized(writeLock) {
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, target.name + ".tmp")
            write(temp)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }
    }

    fun delete(id: String) {
        synchronized(writeLock) {
            File(root, id).deleteRecursively()
            sessionCache.remove(File(File(root, id), SESSION_FILE).absolutePath)
        }
    }

    /** Removes clips that were recorded or imported but never finished analysing. */
    fun deleteAbandoned(olderThanMs: Long = 60 * 60 * 1000L) {
        val cutoff = System.currentTimeMillis() - olderThanMs
        root.listFiles().orEmpty()
            .filter { !File(it, SESSION_FILE).exists() && it.lastModified() < cutoff }
            .forEach { dir ->
                synchronized(writeLock) { dir.deleteRecursively() }
                sessionCache.remove(File(dir, SESSION_FILE).absolutePath)
            }
    }

    /** Bytes used by the saved videos, and by everything else kept for each session. */
    fun storageUsage(): StorageUsage {
        var video = 0L
        var other = 0L
        root.listFiles().orEmpty().forEach { dir ->
            dir.listFiles().orEmpty().forEach { file ->
                if (file.name == "video.mp4") video += file.length() else other += file.length()
            }
        }
        return StorageUsage(videoBytes = video, otherBytes = other)
    }

    /**
     * Deletes the video of every finished session recorded before [cutoffMs], keeping its results and
     * pose data. Returns how many videos were removed and the bytes freed.
     */
    fun deleteVideosBefore(cutoffMs: Long): Pair<Int, Long> {
        var count = 0
        var freed = 0L
        list().filter { it.createdAt < cutoffMs }.forEach { session ->
            val video = existingVideoFile(session.id)
            if (video.exists()) {
                freed += video.length()
                if (video.delete()) count++
            }
        }
        return count to freed
    }

    /** Whether this session still has its video. Results remain after the video is removed. */
    fun hasVideo(id: String): Boolean = existingVideoFile(id).exists()

    fun hasPose(id: String): Boolean = File(File(root, id), POSE_FILE).exists()

    fun saveCaptureInfo(id: String, info: CaptureInfo) {
        writeSafely(File(dir(id), CAPTURE_FILE)) { it.writeText(json.encodeToString(info)) }
    }

    fun loadCaptureInfo(id: String): CaptureInfo {
        val file = File(File(root, id), CAPTURE_FILE)
        if (!file.exists()) return CaptureInfo()
        return runCatching { json.decodeFromString<CaptureInfo>(file.readText()) }.getOrDefault(CaptureInfo())
    }

    fun saveRun(run: WholeRun) {
        writeSafely(File(runsRoot, "${run.id}.json")) { it.writeText(json.encodeToString(run)) }
    }

    fun getRun(id: String): WholeRun? {
        val file = File(runsRoot, "$id.json")
        if (!file.exists()) return null
        return runCatching { json.decodeFromString<WholeRun>(file.readText()) }.getOrNull()
    }

    fun listRuns(): List<WholeRun> = runsRoot.listFiles().orEmpty()
        .filter { it.extension == "json" }
        .mapNotNull { getRun(it.nameWithoutExtension) }
        .sortedByDescending { it.startedAt }

    /** Deletes the run and every clip taken during it. */
    fun deleteRun(id: String) {
        list().filter { it.runId == id }.forEach { delete(it.id) }
        File(runsRoot, "$id.json").delete()
    }

    fun savePose(id: String, track: PoseTrack) = writeSafely(File(dir(id), POSE_FILE)) { file ->
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeInt(POSE_FORMAT)
            out.writeFloat(track.fps)
            out.writeInt(track.width)
            out.writeInt(track.height)
            out.writeInt(track.frames.size)
            for (frame in track.frames) {
                out.writeBoolean(frame != null)
                if (frame == null) continue
                for (i in 0 until Landmark.COUNT) {
                    out.writeFloat(frame.x[i])
                    out.writeFloat(frame.y[i])
                    out.writeFloat(frame.visibility[i])
                }
            }
        }
    }

    fun loadPose(id: String): PoseTrack? {
        val file = File(File(root, id), POSE_FILE)
        if (!file.exists()) return null
        // A file cut short (by an older version that wrote in place) reads as "no poses", not a crash.
        return runCatching { readPose(file) }.getOrNull()
    }

    private fun readPose(file: File): PoseTrack? =
        DataInputStream(file.inputStream().buffered()).use { input ->
            if (input.readInt() != POSE_FORMAT) return null
            val fps = input.readFloat()
            val width = input.readInt()
            val height = input.readInt()
            val count = input.readInt()
            if (count !in 0..MAX_POSE_FRAMES) return null
            val frames = List(count) {
                if (!input.readBoolean()) return@List null
                val x = FloatArray(Landmark.COUNT)
                val y = FloatArray(Landmark.COUNT)
                val visibility = FloatArray(Landmark.COUNT)
                for (i in 0 until Landmark.COUNT) {
                    x[i] = input.readFloat()
                    y[i] = input.readFloat()
                    visibility[i] = input.readFloat()
                }
                FramePose(x, y, visibility)
            }
            PoseTrack(fps, width, height, frames)
        }

    private fun dir(id: String) = File(root, id).apply { mkdirs() }

    /** A parsed session with the file's modified time and size when it was read. */
    private class CachedSession(val modified: Long, val length: Long, val session: Session)

    internal companion object {
        /** Shared by every instance, keyed by absolute path, so reopening screens doesn't reparse every file. */
        private val sessionCache = ConcurrentHashMap<String, CachedSession>()
        private val writeLock = Any()

        const val SESSION_FILE = "session.json"
        const val CAPTURE_FILE = "capture.json"
        const val POSE_FILE = "pose.bin"

        /** Far more than any clip holds (30 s at 240 fps is 7,200), to refuse a corrupt header. */
        const val MAX_POSE_FRAMES = 100_000
        const val POSE_FORMAT = 1
    }
}
