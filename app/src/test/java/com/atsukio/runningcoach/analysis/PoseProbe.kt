package com.atsukio.runningcoach.analysis

import com.atsukio.runningcoach.data.SessionRepository
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Hand-run diagnostics for the pose cleaner on real clips; skipped unless POSE_PROBE_DIR is set. See AGENTS.md. */
class PoseProbe {
    /** POSE_PROBE_FRAMES=<folder of f_NNN.png>, POSE_PROBE_CLIP=<id>, POSE_PROBE_TAG=<name>: legs over the video. */
    @Test
    fun overlay() {
        val dir = System.getenv("POSE_PROBE_DIR")
        val framesDir = System.getenv("POSE_PROBE_FRAMES")
        val clip = System.getenv("POSE_PROBE_CLIP")
        assumeTrue(dir != null && framesDir != null && clip != null)
        val tag = System.getenv("POSE_PROBE_TAG") ?: "out"
        val raw = SessionRepository(File(dir!!)).loadPose(clip!!)!!
        val clean = PoseCleaner.clean(raw)
        val files = File(framesDir!!).listFiles { f -> f.name.matches(Regex("f_\\d+\\.png")) }!!.sortedBy { it.name }
        val tiles = files.map { file ->
            val f = file.name.substring(2, 5).toInt()
            val img = ImageIO.read(file)
            val g = img.createGraphics()
            g.stroke = BasicStroke(3f)
            fun draw(t: PoseTrack, legs: List<Pair<IntArray, Color>>) {
                val p = t.frames.getOrNull(f) ?: return
                for ((leg, col) in legs) {
                    g.color = col
                    for (k in 0 until leg.size - 1) {
                        val a = leg[k]; val b = leg[k + 1]
                        if (p.x[a].isNaN() || p.x[b].isNaN()) continue
                        g.drawLine((p.x[a] * img.width).toInt(), (p.y[a] * img.height).toInt(), (p.x[b] * img.width).toInt(), (p.y[b] * img.height).toInt())
                    }
                }
            }
            val left = intArrayOf(Landmark.LEFT_HIP, Landmark.LEFT_KNEE, Landmark.LEFT_ANKLE, Landmark.LEFT_HEEL, Landmark.LEFT_FOOT_INDEX)
            val right = intArrayOf(Landmark.RIGHT_HIP, Landmark.RIGHT_KNEE, Landmark.RIGHT_ANKLE, Landmark.RIGHT_HEEL, Landmark.RIGHT_FOOT_INDEX)
            draw(clean, listOf(left to Color(60, 140, 255), right to Color(255, 150, 40)))
            g.color = Color.WHITE
            g.drawString("$f", 6, 16)
            // Crop to the legs: around the cleaned hips and feet.
            val p = clean.frames[f] ?: raw.frames[f]!!
            val xs = (left + right).map { p.x[it] * img.width }.filter { !it.isNaN() }
            val ys = (left + right).map { p.y[it] * img.height }.filter { !it.isNaN() }
            val cx = xs.average().toInt(); val top = (ys.minOrNull() ?: 0f).toInt() - 20
            val x0 = (cx - 90).coerceIn(0, img.width - 180); val y0 = top.coerceIn(0, img.height - 200)
            img.getSubimage(x0, y0, 180, 200).also { sub -> sub.createGraphics().apply { color = Color.WHITE; drawString("$f", 4, 14) } }
        }
        val cols = 10
        val sheet = BufferedImage(cols * 180, ((tiles.size + cols - 1) / cols) * 200, BufferedImage.TYPE_INT_RGB)
        val sg = sheet.createGraphics()
        tiles.forEachIndexed { i, t -> sg.drawImage(t, (i % cols) * 180, (i / cols) * 200, null) }
        ImageIO.write(sheet, "png", File(framesDir, "sheet_$tag.png"))
    }

    /** Lists the runs of frames the cleaner's leg labelling swaps, per clip. */
    @Test
    fun swaps() {
        val dir = System.getenv("POSE_PROBE_DIR")
        assumeTrue(dir != null)
        val root = File(dir!!)
        val repo = SessionRepository(root)
        val out = StringBuilder()
        for (id in File(root, "sessions").list().orEmpty().sorted()) {
            val raw = repo.loadPose(id) ?: continue
            val clean = PoseCleaner.clean(raw)
            // A frame counts as swapped when the cleaned left ankle sits nearer the raw right ankle.
            val runs = mutableListOf<IntRange>()
            var start = -1
            for (f in raw.frames.indices) {
                val r = raw.frames[f]; val c = clean.frames[f]
                val sw = r != null && c != null && run {
                    fun d(i: Int, j: Int) = Math.hypot(((c.x[i] - r.x[j]) * raw.width).toDouble(), ((c.y[i] - r.y[j]) * raw.height).toDouble())
                    d(Landmark.LEFT_ANKLE, Landmark.RIGHT_ANKLE) + d(Landmark.RIGHT_ANKLE, Landmark.LEFT_ANKLE) <
                        d(Landmark.LEFT_ANKLE, Landmark.LEFT_ANKLE) + d(Landmark.RIGHT_ANKLE, Landmark.RIGHT_ANKLE)
                }
                if (sw && start < 0) start = f
                if (!sw && start >= 0) { runs += start until f; start = -1 }
            }
            if (start >= 0) runs += start until raw.frames.size
            out.appendLine("${id.take(8)} ${runs.size} runs, ${runs.sumOf { it.count() }} frames: ${runs.joinToString { "${it.first}-${it.last}" }}")
        }
        File(root, "swaps.txt").writeText(out.toString())
    }

    @Test
    fun chart() {
        val dir = System.getenv("POSE_PROBE_DIR")
        assumeTrue(dir != null)
        val root = File(dir!!)
        val repo = SessionRepository(root)
        val ids = File(root, "sessions").list().orEmpty().sorted()
        val rowH = 110
        val rows = 3
        val w = 1800
        val img = BufferedImage(w, ids.size * rows * rowH, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(16, 20, 18); g.fillRect(0, 0, img.width, img.height)
        val report = StringBuilder()
        ids.forEachIndexed { c, id ->
            val raw = repo.loadPose(id) ?: return@forEachIndexed
            val clean = PoseCleaner.clean(raw)
            val n = raw.frames.size
            fun series(t: PoseTrack, lm: Int) = DoubleArray(n) { t.frames[it]?.x?.get(lm)?.toDouble() ?: Double.NaN }
            val plots = listOf(
                "raw ankle" to (series(raw, Landmark.LEFT_ANKLE) to series(raw, Landmark.RIGHT_ANKLE)),
                "clean ankle" to (series(clean, Landmark.LEFT_ANKLE) to series(clean, Landmark.RIGHT_ANKLE)),
                "clean knee" to (series(clean, Landmark.LEFT_KNEE) to series(clean, Landmark.RIGHT_KNEE)),
            )
            val all = plots.flatMap { (_, p) -> (p.first + p.second).filter { !it.isNaN() } }
            val lo = all.minOrNull() ?: 0.0
            val hi = all.maxOrNull() ?: 1.0
            plots.forEachIndexed { r, (name, p) ->
                val top = (c * rows + r) * rowH
                g.color = Color(40, 50, 45); g.drawLine(0, top, w, top)
                g.color = Color.WHITE; g.drawString("${id.take(8)} $name  fps=${raw.fps} n=$n", 4, top + 12)
                g.stroke = BasicStroke(1.5f)
                for ((s, col) in listOf(p.first to Color(80, 160, 255), p.second to Color(255, 160, 60))) {
                    g.color = col
                    for (f in 1 until n) {
                        if (s[f].isNaN() || s[f - 1].isNaN()) continue
                        val x0 = ((f - 1) * (w - 1.0) / n).toInt(); val x1 = (f * (w - 1.0) / n).toInt()
                        fun yy(v: Double) = top + rowH - 6 - ((v - lo) / (hi - lo + 1e-9) * (rowH - 22)).toInt()
                        g.drawLine(x0, yy(s[f - 1]), x1, yy(s[f]))
                    }
                }
            }
            // Frame-to-frame label exchanges left in the cleaned track (whole leg).
            val legL = intArrayOf(Landmark.LEFT_KNEE, Landmark.LEFT_ANKLE, Landmark.LEFT_HEEL, Landmark.LEFT_FOOT_INDEX)
            val legR = intArrayOf(Landmark.RIGHT_KNEE, Landmark.RIGHT_ANKLE, Landmark.RIGHT_HEEL, Landmark.RIGHT_FOOT_INDEX)
            fun flips(t: PoseTrack): List<Int> = (1 until n).filter { f ->
                val a = t.frames[f - 1] ?: return@filter false
                val b = t.frames[f] ?: return@filter false
                var keep = 0.0; var swap = 0.0
                for (k in legL.indices) {
                    fun d(p: FramePose, i: Int, q: FramePose, j: Int) =
                        Math.hypot(((p.x[i] - q.x[j]) * t.width).toDouble(), ((p.y[i] - q.y[j]) * t.height).toDouble())
                    keep += d(b, legL[k], a, legL[k]) + d(b, legR[k], a, legR[k])
                    swap += d(b, legL[k], a, legR[k]) + d(b, legR[k], a, legL[k])
                }
                !keep.isNaN() && swap < 0.5 * keep && keep - swap > 0.02 * maxOf(t.width, t.height)
            }
            val fr = flips(raw); val fc = flips(clean)
            val m = (GaitAnalyzer.analyze(raw, 175.0) as? GaitResult.Success)?.metrics
            fun r(v: Double?) = v?.let { "%.1f".format(it) } ?: "-"
            val lc = m?.frontal?.leftContacts.orEmpty()
            report.appendLine(
                "${id.take(8)} ${m?.view} flips raw=${fr.size} clean=${fc.size} | spm=${r(m?.cadenceSpm)} steps=${m?.stepCount} " +
                    "landings=${m?.contactFrames?.size} L/R=${lc.count { it }}/${lc.count { !it }} ahead=${r(m?.overstrideCm)} " +
                    "asym=${r(m?.overstrideAsymmetryCm)} shin=${r(m?.shinAngleDeg)} knee=${r(m?.kneeFlexionAtContactDeg)} " +
                    "hipdrop=${r(m?.frontal?.let { it.pelvicDropLeftDeg })}/${r(m?.frontal?.let { it.pelvicDropRightDeg })}",
            )
        }
        ImageIO.write(img, "png", File(root, "chart.png"))
        File(root, "report.txt").writeText(report.toString())
    }
}
