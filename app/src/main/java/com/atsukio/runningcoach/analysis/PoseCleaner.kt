package com.atsukio.runningcoach.analysis

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Fixes the mistakes pose detection makes on side-on running footage, before anything is measured or drawn:
 * left and right legs swapped, single-frame jumps to the wrong place, short dropouts, and jitter.
 * The smoothing is centred on each frame, so unlike MediaPipe's own tracking filter it doesn't lag fast feet.
 */
object PoseCleaner {

    /** The cleaned track in normalised coordinates, for drawing. Landmarks that couldn't be recovered are NaN. */
    fun clean(track: PoseTrack): PoseTrack {
        val c = pixels(track)
        val frames = (0 until c.size).map { f ->
            if ((0 until Landmark.COUNT).all { c.xs[it][f].isNaN() }) return@map null
            FramePose(
                x = FloatArray(Landmark.COUNT) { (c.xs[it][f] / track.width).toFloat() },
                y = FloatArray(Landmark.COUNT) { (c.ys[it][f] / track.height).toFloat() },
                visibility = c.visibility[f] ?: FloatArray(Landmark.COUNT) { FILLED_VISIBILITY },
            )
        }
        return PoseTrack(track.fps, track.width, track.height, frames)
    }

    internal class Cleaned(
        val xs: Array<DoubleArray>,
        val ys: Array<DoubleArray>,
        val visibility: Array<FloatArray?>,
        val size: Int,
    )

    /** The cleaned track in pixels, as the gait analysis uses it. */
    internal fun pixels(track: PoseTrack): Cleaned {
        val n = track.frames.size
        val xs = Array(Landmark.COUNT) { DoubleArray(n) { Double.NaN } }
        val ys = Array(Landmark.COUNT) { DoubleArray(n) { Double.NaN } }
        val visibility = arrayOfNulls<FloatArray>(n)
        track.frames.forEachIndexed { f, pose ->
            if (pose == null) return@forEachIndexed
            visibility[f] = pose.visibility.copyOf()
            for (i in 0 until Landmark.COUNT) {
                xs[i][f] = pose.x[i].toDouble() * track.width
                ys[i][f] = pose.y[i].toDouble() * track.height
            }
        }
        val scale = max(track.width, track.height).toDouble()
        fixClearSwaps(xs, ys, visibility, n, scale)
        fixLegSwaps(xs, ys, visibility, n, scale, max(1, (track.fps * MAX_FLICKER_SEC).roundToInt()))
        val spikeWindow = max(2, (track.fps * 0.05).roundToInt())
        for (i in 0 until Landmark.COUNT) removeSpikes(xs[i], ys[i], spikeWindow, SPIKE_MIN_FRACTION * scale)

        val maxGap = max(1, (track.fps * 0.1).roundToInt())
        val halfWindow = max(1, (track.fps / 60).roundToInt())
        for (i in 0 until Landmark.COUNT) {
            fillGaps(xs[i], maxGap)
            fillGaps(ys[i], maxGap)
            xs[i] = smooth(xs[i], halfWindow)
            ys[i] = smooth(ys[i], halfWindow)
        }
        return Cleaned(xs, ys, visibility, n)
    }

    /**
     * Seen from the side, the two legs look alike and the detector sometimes swaps them. Where the swapped
     * labels continue each leg's recent motion far better than the given ones, swap them back. This catches
     * clear swaps, however long; [fixLegSwaps] then deals with the short flickers this misses.
     */
    private fun fixClearSwaps(
        xs: Array<DoubleArray>,
        ys: Array<DoubleArray>,
        visibility: Array<FloatArray?>,
        n: Int,
        scale: Double,
    ) {
        fun point(i: Int, f: Int): Vec2? =
            if (f < 0 || xs[i][f].isNaN()) null else Vec2(xs[i][f], ys[i][f])

        fun predicted(i: Int, f: Int): Vec2? {
            val previous = point(i, f - 1) ?: return null
            val before = point(i, f - 2) ?: return previous
            return previous + (previous - before)
        }

        for (f in 1 until n) {
            var keep = 0.0
            var swap = 0.0
            var complete = true
            for (k in CLEAR_LEFT.indices) {
                val left = point(CLEAR_LEFT[k], f)
                val right = point(CLEAR_RIGHT[k], f)
                val leftNext = predicted(CLEAR_LEFT[k], f)
                val rightNext = predicted(CLEAR_RIGHT[k], f)
                if (left == null || right == null || leftNext == null || rightNext == null) {
                    complete = false
                    break
                }
                keep += (left - leftNext).length + (right - rightNext).length
                swap += (right - leftNext).length + (left - rightNext).length
            }
            if (!complete || swap >= SWAP_RATIO * keep || keep - swap < SWAP_MIN_FRACTION * scale) continue
            // The hips go with the legs: the detector labels a whole side at once.
            for (k in LEFT_LEG.indices) {
                val a = LEFT_LEG[k]
                val b = RIGHT_LEG[k]
                xs[a][f] = xs[b][f].also { xs[b][f] = xs[a][f] }
                ys[a][f] = ys[b][f].also { ys[b][f] = ys[a][f] }
                visibility[f]?.let { v -> v[a] = v[b].also { v[b] = v[a] } }
            }
        }
    }

    /**
     * Seen from the side, the two legs look alike and the detector swaps them, often flickering back and forth
     * for a few frames while the legs pass each other. Deciding frame by frame missed those bursts, so the
     * labelling is chosen for each unbroken run of frames at once (Viterbi): the one where every leg point
     * best keeps its own speed, with a cost for each switch so noise alone doesn't cause one.
     */
    private fun fixLegSwaps(
        xs: Array<DoubleArray>,
        ys: Array<DoubleArray>,
        visibility: Array<FloatArray?>,
        n: Int,
        scale: Double,
        maxFlicker: Int,
    ) {
        val legPx = legLength(xs, ys, scale)
        fun complete(f: Int) = LEFT_LEG.indices.all { k ->
            !xs[LEFT_LEG[k]][f].isNaN() && !ys[LEFT_LEG[k]][f].isNaN() &&
                !xs[RIGHT_LEG[k]][f].isNaN() && !ys[RIGHT_LEG[k]][f].isNaN()
        }
        var start = 0
        while (start < n) {
            if (!complete(start)) {
                start++
                continue
            }
            var end = start
            while (end + 1 < n && complete(end + 1)) end++
            val swapped = flickers(legLabels(xs, ys, start, end, SWITCH_COST_FRACTION * legPx), maxFlicker)
            for (f in start..end) {
                if (!swapped[f - start]) continue
                for (k in LEFT_LEG.indices) {
                    val a = LEFT_LEG[k]
                    val b = RIGHT_LEG[k]
                    xs[a][f] = xs[b][f].also { xs[b][f] = xs[a][f] }
                    ys[a][f] = ys[b][f].also { ys[b][f] = ys[a][f] }
                    visibility[f]?.let { v -> v[a] = v[b].also { v[b] = v[a] } }
                }
            }
            start = end + 1
        }
    }

    /**
     * For frames [from]..[to], all with both legs present, which frames to swap. The state is the pair
     * (previous frame swapped, this frame swapped), so each step can be scored against a constant-speed
     * prediction from the two frames before it.
     */
    /**
     * Of the frames [labels] would swap, only those in short flickers: runs of at most [maxLength] frames that
     * disagree with the frames on both sides. Longer stretches keep the detector's labels. On real clips the
     * whole-clip labelling sometimes chose the wrong side over a long stretch, which moved cadence, while the
     * visible glitch is the flicker.
     */
    internal fun flickers(labels: BooleanArray, maxLength: Int): BooleanArray {
        val trend = labels.copyOf()
        while (true) {
            // Shortest run that has a run on at least one side; flipping it merges it into its neighbours.
            var bestStart = -1
            var bestLength = Int.MAX_VALUE
            var start = 0
            var runs = 0
            while (start < trend.size) {
                var end = start
                while (end + 1 < trend.size && trend[end + 1] == trend[start]) end++
                val length = end - start + 1
                runs++
                if (length <= maxLength && length < bestLength) {
                    bestLength = length
                    bestStart = start
                }
                start = end + 1
            }
            if (runs <= 1 || bestStart < 0) break
            for (f in bestStart until bestStart + bestLength) trend[f] = !trend[f]
        }
        return BooleanArray(labels.size) { labels[it] != trend[it] }
    }

    internal fun legLabels(xs: Array<DoubleArray>, ys: Array<DoubleArray>, from: Int, to: Int, switchCost: Double): BooleanArray {
        val m = to - from + 1
        val result = BooleanArray(m)
        if (m < 2) return result

        // Position of a leg point at frame f (relative), for leg side 0 (left) or 1 (right) under labelling s.
        fun index(side: Int, s: Int, k: Int) = if ((side xor s) == 0) LEFT_LEG[k] else RIGHT_LEG[k]
        fun stepCost(f: Int, a: Int, b: Int, c: Int): Double {
            var total = 0.0
            for (k in LEFT_LEG.indices) for (side in 0..1) {
                val now = index(side, c, k)
                val prev = index(side, b, k)
                val x = xs[now][from + f]
                val y = ys[now][from + f]
                val px: Double
                val py: Double
                if (a < 0) {
                    px = xs[prev][from + f - 1]
                    py = ys[prev][from + f - 1]
                } else {
                    val before = index(side, a, k)
                    px = 2 * xs[prev][from + f - 1] - xs[before][from + f - 2]
                    py = 2 * ys[prev][from + f - 1] - ys[before][from + f - 2]
                }
                total += kotlin.math.hypot(x - px, y - py)
            }
            return total + if (b != c) switchCost else 0.0
        }

        // State = previous * 2 + current.
        var cost = DoubleArray(4) { st -> stepCost(1, -1, st shr 1, st and 1) }
        val back = Array(m) { ByteArray(4) }
        for (f in 2 until m) {
            val next = DoubleArray(4) { Double.MAX_VALUE }
            for (st in 0 until 4) {
                val b = st shr 1
                val c = st and 1
                for (a in 0..1) {
                    val total = cost[a * 2 + b] + stepCost(f, a, b, c)
                    if (total < next[st]) {
                        next[st] = total
                        back[f][st] = a.toByte()
                    }
                }
            }
            cost = next
        }
        var st = cost.indices.minBy { cost[it] }
        for (f in m - 1 downTo 1) {
            result[f] = (st and 1) == 1
            result[f - 1] = (st shr 1) == 1
            if (f >= 2) st = back[f][st] * 2 + (st shr 1)
        }
        // Swapping every frame costs the same, so which leg is "left" comes from the detector's majority.
        if (result.count { it } * 2 > m) for (f in 0 until m) result[f] = !result[f]
        return result
    }

    /**
     * The runner's median hip-to-ankle length in pixels, so the switch cost suits a small runner in a portrait
     * frame as well as a close one; [fallback] when no frame has both.
     */
    private fun legLength(xs: Array<DoubleArray>, ys: Array<DoubleArray>, fallback: Double): Double {
        val lengths = xs[Landmark.LEFT_HIP].indices.mapNotNull { f ->
            val hx = (xs[Landmark.LEFT_HIP][f] + xs[Landmark.RIGHT_HIP][f]) / 2
            val hy = (ys[Landmark.LEFT_HIP][f] + ys[Landmark.RIGHT_HIP][f]) / 2
            val ax = (xs[Landmark.LEFT_ANKLE][f] + xs[Landmark.RIGHT_ANKLE][f]) / 2
            val ay = (ys[Landmark.LEFT_ANKLE][f] + ys[Landmark.RIGHT_ANKLE][f]) / 2
            kotlin.math.hypot(ax - hx, ay - hy).takeIf { !it.isNaN() && it > 0 }
        }.sorted()
        return if (lengths.isEmpty()) fallback * FALLBACK_LEG_FRACTION else lengths[lengths.size / 2]
    }

    // The hips are included: the detector labels a whole side at once, so swapping only the legs left the
    // drawn hip-to-knee lines crossed.
    private val LEFT_LEG = intArrayOf(
        Landmark.LEFT_HIP, Landmark.LEFT_KNEE, Landmark.LEFT_ANKLE, Landmark.LEFT_HEEL, Landmark.LEFT_FOOT_INDEX,
    )
    private val RIGHT_LEG = intArrayOf(
        Landmark.RIGHT_HIP, Landmark.RIGHT_KNEE, Landmark.RIGHT_ANKLE, Landmark.RIGHT_HEEL, Landmark.RIGHT_FOOT_INDEX,
    )

    // The clear-swap check scores the lower legs only, as it always has; the hips barely move between frames.
    private val CLEAR_LEFT = intArrayOf(Landmark.LEFT_KNEE, Landmark.LEFT_ANKLE, Landmark.LEFT_HEEL, Landmark.LEFT_FOOT_INDEX)
    private val CLEAR_RIGHT = intArrayOf(Landmark.RIGHT_KNEE, Landmark.RIGHT_ANKLE, Landmark.RIGHT_HEEL, Landmark.RIGHT_FOOT_INDEX)
    private const val SWAP_RATIO = 0.5
    private const val SWAP_MIN_FRACTION = 0.02

    /** Each left/right switch must save this much motion error (a fraction of leg length), so noise doesn't swap. */
    private const val SWITCH_COST_FRACTION = 0.1

    /** The longest left/right flicker corrected, in seconds; longer stretches keep the detector's labels. */
    private const val MAX_FLICKER_SEC = 0.15

    /** Leg length as a fraction of the frame's long side when it can't be measured. */
    private const val FALLBACK_LEG_FRACTION = 0.2
    private const val SPIKE_MIN_FRACTION = 0.015
    private const val FILLED_VISIBILITY = 1f
}

/**
 * Removes points that jump away from their neighbours for a frame or two: further than [minPx] and far
 * outside the usual scatter around the median point of the surrounding ±[half] frames. Smooth fast
 * motion stays, because the median of a steady movement is the middle frame itself.
 */
internal fun removeSpikes(x: DoubleArray, y: DoubleArray, half: Int, minPx: Double) {
    val spikes = BooleanArray(x.size)
    // Scratch buffers, reused: this runs for every landmark on every frame, and building lists for each
    // window made millions of short-lived objects on a long clip.
    val wx = DoubleArray(2 * half + 1)
    val wy = DoubleArray(2 * half + 1)
    val sorted = DoubleArray(2 * half + 1)
    fun median(values: DoubleArray, n: Int): Double {
        values.copyInto(sorted, 0, 0, n)
        java.util.Arrays.sort(sorted, 0, n)
        return (sorted[(n - 1) / 2] + sorted[n / 2]) / 2
    }
    for (i in x.indices) {
        if (x[i].isNaN()) continue
        var n = 0
        for (j in max(0, i - half)..minOf(x.lastIndex, i + half)) {
            if (x[j].isNaN() || y[j].isNaN()) continue
            wx[n] = x[j]
            wy[n] = y[j]
            n++
        }
        if (n < 3) continue
        val cx = median(wx, n)
        val cy = median(wy, n)
        for (k in 0 until n) wx[k] = kotlin.math.hypot(wx[k] - cx, wy[k] - cy)
        val scatter = median(wx, n)
        val deviation = kotlin.math.hypot(x[i] - cx, y[i] - cy)
        if (deviation > max(minPx, 4 * 1.4826 * scatter)) spikes[i] = true
    }
    for (i in x.indices) if (spikes[i]) {
        x[i] = Double.NaN
        y[i] = Double.NaN
    }
}
