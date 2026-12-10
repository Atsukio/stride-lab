package com.atsukio.runningcoach

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.atsukio.runningcoach.analysis.GaitAnalyzer
import com.atsukio.runningcoach.analysis.GaitResult
import com.atsukio.runningcoach.analysis.Landmark
import com.atsukio.runningcoach.analysis.PoseTrack
import com.atsukio.runningcoach.pose.PoseExtractor
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataOutputStream
import java.io.File
import kotlin.math.hypot

/**
 * Not a real test: analyses saved clips and writes where the time went,
 * the figures and detection-quality signals to `cache/bench/pipeline.txt`, plus each raw track as
 * `cache/bench/<id>_<mode>.bin` (pose.bin format) for overlays. Only reads the clips. Run by hand with
 * `am instrument -w -e bench true -e clips <id,id> -e class com.atsukio.runningcoach.PipelineBenchmarkTest ...`.
 */
class PipelineBenchmarkTest {
    @Test
    fun compare(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("bench") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val ids = args.getString("clips").orEmpty().split(",").filter { it.isNotBlank() }
        val modes = args.getString("modes")?.split(",") ?: listOf("plain")
        val dir = File(context.cacheDir, "bench").apply { mkdirs() }
        val out = StringBuilder()
        for ((c, id) in ids.withIndex()) {
            val video = File(context.filesDir, "sessions/$id/video.mp4")
            if (!video.exists()) continue
            val order = if (c % 2 == 0) modes else modes.reversed()
            for (mode in order) {
                val extractor = PoseExtractor(context, useGpu = true)
                // "w3" runs three detectors side by side; "plain" keeps the app's own choice.
                extractor.workersOverride = Regex("w([0-9]+)").find(mode)?.groupValues?.get(1)?.toInt()
                val started = System.nanoTime()
                val track = extractor.extract(video) { }.track
                val seconds = (System.nanoTime() - started) / 1e9
                save(track, File(dir, "${id.take(8)}_$mode.bin"))
                val m = (GaitAnalyzer.analyze(track, runnerHeightCm = 175.0) as? GaitResult.Success)?.metrics
                fun r(v: Double?) = v?.let { "%.1f".format(it) } ?: "-"
                out.appendLine(
                    "${id.take(8)} ${mode.padEnd(8)} ${"%.1f".format(seconds)}s | ${quality(track)} | spm=${r(m?.cadenceSpm)} steps=${m?.stepCount} " +
                        "ahead=${r(m?.overstrideCm)} shin=${r(m?.shinAngleDeg)} knee=${r(m?.kneeFlexionAtContactDeg)}",
                )
                out.appendLine("    ${extractor.lastStats}")
                File(dir, "pipeline.txt").writeText(out.toString())
            }
        }
        Log.i("PipelineBenchmark", out.toString())
    }

    /** Signals that need no ground truth: runner found, foot visibility, raw left/right flickers, foot jitter. */
    private fun quality(t: PoseTrack): String {
        val found = t.frames.count { it != null }
        val feet = intArrayOf(Landmark.LEFT_HEEL, Landmark.RIGHT_HEEL, Landmark.LEFT_FOOT_INDEX, Landmark.RIGHT_FOOT_INDEX)
        val vis = t.frames.filterNotNull().flatMap { p -> feet.map { p.visibility[it].toDouble() } }.average()
        fun pt(f: Int, i: Int) = t.frames[f]?.let { doubleArrayOf(it.x[i] * t.width.toDouble(), it.y[i] * t.height.toDouble()) }
        val legs = t.frames.filterNotNull().map {
            hypot(((it.x[Landmark.LEFT_HIP] - it.x[Landmark.LEFT_ANKLE]) * t.width).toDouble(), ((it.y[Landmark.LEFT_HIP] - it.y[Landmark.LEFT_ANKLE]) * t.height).toDouble())
        }.sorted()
        val leg = legs.getOrElse(legs.size / 2) { 1.0 }
        val left = intArrayOf(Landmark.LEFT_KNEE, Landmark.LEFT_ANKLE, Landmark.LEFT_HEEL, Landmark.LEFT_FOOT_INDEX)
        val right = intArrayOf(Landmark.RIGHT_KNEE, Landmark.RIGHT_ANKLE, Landmark.RIGHT_HEEL, Landmark.RIGHT_FOOT_INDEX)
        var flips = 0
        val jitter = mutableListOf<Double>()
        for (f in 2 until t.frames.size) {
            var keep = 0.0
            var swap = 0.0
            var ok = true
            for (k in left.indices) {
                val a0 = pt(f - 1, left[k]); val b0 = pt(f - 1, right[k]); val a1 = pt(f, left[k]); val b1 = pt(f, right[k])
                if (a0 == null || b0 == null || a1 == null || b1 == null) { ok = false; break }
                keep += hypot(a1[0] - a0[0], a1[1] - a0[1]) + hypot(b1[0] - b0[0], b1[1] - b0[1])
                swap += hypot(a1[0] - b0[0], a1[1] - b0[1]) + hypot(b1[0] - a0[0], b1[1] - a0[1])
            }
            if (ok && swap < 0.5 * keep && keep - swap > 0.1 * leg) flips++
            for (i in feet) {
                val p0 = pt(f - 2, i); val p1 = pt(f - 1, i); val p2 = pt(f, i)
                if (p0 != null && p1 != null && p2 != null) {
                    jitter += hypot(p2[0] - 2 * p1[0] + p0[0], p2[1] - 2 * p1[1] + p0[1]) / leg
                }
            }
        }
        jitter.sort()
        return "found=$found/${t.frames.size} footVis=%.2f flips=$flips jitter=%.1f%%".format(
            vis, 100 * jitter.getOrElse(jitter.size / 2) { 0.0 },
        )
    }

    private fun save(track: PoseTrack, file: File) {
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeInt(1)
            out.writeFloat(track.fps)
            out.writeInt(track.width)
            out.writeInt(track.height)
            out.writeInt(track.frames.size)
            for (frame in track.frames) {
                out.writeBoolean(frame != null)
                if (frame == null) continue
                for (i in 0 until Landmark.COUNT) {
                    out.writeFloat(frame.x[i]); out.writeFloat(frame.y[i]); out.writeFloat(frame.visibility[i])
                }
            }
        }
    }
}
