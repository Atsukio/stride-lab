package com.atsukio.runningcoach.pose

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.atsukio.runningcoach.analysis.FramePose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What live analysis saw during one recording. Kept in memory only, until the clip is analysed. */
class LiveResult internal constructor(
    internal val thumbs: List<LiveAlignment.Thumb>,
    internal val poses: List<LiveAlignment.TimedPose>,
    internal val frameWidth: Int,
    internal val frameHeight: Int,
    internal val beginNs: Long,
    internal val gotHot: Boolean,
    internal val camera60Fps: Boolean,
    internal val usedGpu: Boolean,
)

/** The latest live pose, for drawing on the camera preview and checking framing. */
class LivePreview(val pose: FramePose?, val brightness: Int, val frameWidth: Int, val frameHeight: Int)

/** Hands live results from the capture screen to the analysis screen. */
object LiveResults {
    private val results = ConcurrentHashMap<String, LiveResult>()

    fun put(sessionId: String, result: LiveResult) {
        results[sessionId] = result
    }

    fun take(sessionId: String): LiveResult? = results.remove(sessionId)
}

/**
 * Runs pose detection on camera frames: a few times a second before recording, for the framing check,
 * and on every frame it can keep up with while a clip records. Every frame gets a tiny thumbnail so the
 * poses can be matched to the saved video afterwards; frames that arrive while the detectors are busy
 * are skipped for detection. [begin] and [end] bracket one recording.
 */
class LivePoseAnalyzer(
    private val context: Context,
    private val useGpu: Boolean,
    private val camera60Fps: Boolean,
) : ImageAnalysis.Analyzer, AutoCloseable {
    private val lock = Any()
    private val thumbs = ArrayDeque<LiveAlignment.Thumb>()
    private val poses = ArrayList<LiveAlignment.TimedPose>()
    private var recording = false
    private var generation = 0
    private var beginNs = 0L
    private var lastFrameNs = 0L
    private var frameWidth = 0
    private var frameHeight = 0
    // One kind of detector per clip, as in PoseExtractor: mixing GPU and CPU results makes points jitter.
    private val workers = List(if (!useGpu && Runtime.getRuntime().availableProcessors() >= 6) 2 else 1) {
        Worker(preferGpu = useGpu)
    }
    private var lastPreviewNs = 0L
    private val _preview = MutableStateFlow<LivePreview?>(null)

    /** Updated about ten times a second before recording, and as often as possible during it. */
    val preview: StateFlow<LivePreview?> = _preview.asStateFlow()

    fun begin() = synchronized(lock) {
        recording = true
        generation++
        poses.clear()
        beginNs = lastFrameNs
        trim()
    }

    /** Ends the recording and returns what was seen, or null if [begin] wasn't called. */
    fun end(): LiveResult? = synchronized(lock) {
        if (!recording) return null
        recording = false
        generation++
        val result = LiveResult(
            thumbs = thumbs.toList(),
            poses = poses.toList(),
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            beginNs = beginNs,
            gotHot = isHot(),
            camera60Fps = camera60Fps,
            usedGpu = useGpu,
        )
        Log.i(TAG, "Live: ${thumbs.size} frames seen, ${poses.size} analysed")
        thumbs.clear()
        poses.clear()
        result
    }

    override fun analyze(image: ImageProxy) {
        try {
            val timeNs = image.imageInfo.timestamp
            val rotation = image.imageInfo.rotationDegrees
            // Read straight from the camera buffer: making full pictures of all 60 frames a second, as this
            // once did, was more than the phone could keep up with beside recording.
            val plane = image.planes[0]
            val thumb = Thumbnails.ofRgba(plane.buffer, plane.rowStride, plane.pixelStride, image.width, image.height, rotation, timeNs)
            val scale = min(1f, MAX_SIDE.toFloat() / max(image.width, image.height))
            val scaledWidth = (image.width * scale).roundToInt()
            val scaledHeight = (image.height * scale).roundToInt()
            val sideways = rotation == 90 || rotation == 270
            val gen: Int
            val active: Boolean
            val previewDue: Boolean
            synchronized(lock) {
                lastFrameNs = timeNs
                frameWidth = if (sideways) scaledHeight else scaledWidth
                frameHeight = if (sideways) scaledWidth else scaledHeight
                thumbs.addLast(thumb)
                if (!recording) trim()
                while (thumbs.size > MAX_THUMBS) thumbs.removeFirst()
                gen = generation
                active = recording
                // Before recording, a few poses a second is plenty for the framing check and saves battery.
                previewDue = !recording && timeNs - lastPreviewNs >= PREVIEW_INTERVAL_NS
                if (previewDue) lastPreviewNs = timeNs
            }
            val brightness = thumb.gray.sumOf { it.toInt() and 0xff } / max(1, thumb.gray.size)
            // Only a frame a free detector will take becomes a full picture.
            if ((active || previewDue) && workers.any { it.isFree() }) {
                val upright = upright(image.toBitmap(), rotation)
                if (!workers.any { it.tryDetect(upright, timeNs, gen, brightness) }) upright.recycle()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Live frame failed", e)
        } finally {
            image.close()
        }
    }

    override fun close() = workers.forEach { it.close() }

    /** Before recording, keep only the last moment of frames. */
    private fun trim() {
        while (thumbs.isNotEmpty() && lastFrameNs - thumbs.first().timeNs > PRE_ROLL_NS) thumbs.removeFirst()
    }

    private fun isHot(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val power = context.getSystemService(PowerManager::class.java) ?: return false
        return power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
    }

    /** One detector on its own thread, taking a frame only when it's free. */
    private inner class Worker(preferGpu: Boolean) {
        private val executor = Executors.newSingleThreadExecutor()
        private val busy = AtomicBoolean(true)

        @Volatile
        private var landmarker: Landmarker? = null

        init {
            executor.execute {
                landmarker = runCatching { Landmarker(context, preferGpu) }
                    .onFailure { Log.w(TAG, "Live detector failed to start", it) }
                    .getOrNull()
                busy.set(false)
            }
        }

        fun isFree() = landmarker != null && !busy.get()

        fun tryDetect(bitmap: Bitmap, timeNs: Long, gen: Int, brightness: Int): Boolean {
            if (landmarker == null) return false
            if (!busy.compareAndSet(false, true)) return false
            try {
                executor.execute {
                    try {
                        // Read again here: close() clears it on this same thread, so a task queued after the
                        // close never touches a closed detector.
                        val detector = landmarker ?: return@execute
                        val pose = detector.detect(bitmap)
                        synchronized(lock) {
                            if (gen == generation && recording) poses += LiveAlignment.TimedPose(timeNs, pose)
                        }
                        _preview.value = LivePreview(pose, brightness, bitmap.width, bitmap.height)
                    } catch (e: Exception) {
                        Log.w(TAG, "Live detection failed", e)
                    } finally {
                        bitmap.recycle()
                        busy.set(false)
                    }
                }
            } catch (e: Exception) {
                busy.set(false)
                return false
            }
            return true
        }

        fun close() {
            runCatching { executor.execute {
                val l = landmarker
                landmarker = null
                l?.close()
            } }
            executor.shutdown()
        }
    }

    private companion object {
        const val TAG = "LivePoseAnalyzer"
        const val PRE_ROLL_NS = 500_000_000L
        const val PREVIEW_INTERVAL_NS = 100_000_000L
        const val MAX_THUMBS = 4000
        // Same as PoseExtractor.MAX_INPUT_SIDE, so live and video thumbnails are made from the same size.
        const val MAX_SIDE = 720
    }

    private fun upright(raw: Bitmap, rotation: Int): Bitmap {
        val scale = min(1f, MAX_SIDE.toFloat() / max(raw.width, raw.height))
        if (rotation == 0 && scale == 1f) return raw
        val matrix = Matrix().apply {
            postScale(scale, scale)
            postRotate(rotation.toFloat())
        }
        val out = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (out !== raw) raw.recycle()
        return out
    }
}

/**
 * Tiny greyscale copies of frames, for matching live frames to video frames. Each thumbnail pixel averages a
 * small grid of samples over its patch, so a 1280 px camera frame and a 720 px video frame give the same
 * thumbnail without either being scaled first.
 */
internal object Thumbnails {
    private const val LONG_SIDE = 64
    private const val GRID = 4

    fun of(bitmap: Bitmap, timeNs: Long): LiveAlignment.Thumb {
        val w = bitmap.width
        val pixels = IntArray(w * bitmap.height)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, bitmap.height)
        return of(w, bitmap.height, 0, timeNs) { x, y ->
            val p = pixels[y * w + x]
            grey(p shr 16 and 0xff, p shr 8 and 0xff, p and 0xff)
        }
    }

    /** From an RGBA_8888 camera plane, [rotation] degrees clockwise from upright. */
    fun ofRgba(buffer: ByteBuffer, rowStride: Int, pixelStride: Int, width: Int, height: Int, rotation: Int, timeNs: Long) =
        of(width, height, rotation, timeNs) { x, y ->
            val i = y * rowStride + x * pixelStride
            grey(buffer.get(i).toInt() and 0xff, buffer.get(i + 1).toInt() and 0xff, buffer.get(i + 2).toInt() and 0xff)
        }

    /** [width] by [height] is the frame as stored; the thumbnail is turned [rotation] degrees clockwise to upright. */
    fun of(width: Int, height: Int, rotation: Int, timeNs: Long, grey: (x: Int, y: Int) -> Int): LiveAlignment.Thumb {
        val scale = LONG_SIDE.toFloat() / max(width, height)
        val sw = max(1, (width * scale).roundToInt())
        val sh = max(1, (height * scale).roundToInt())
        val small = IntArray(sw * sh)
        for (ty in 0 until sh) {
            for (tx in 0 until sw) {
                var sum = 0
                for (gy in 0 until GRID) {
                    val y = min(height - 1, ((ty + (gy + 0.5f) / GRID) * height / sh).toInt())
                    for (gx in 0 until GRID) {
                        sum += grey(min(width - 1, ((tx + (gx + 0.5f) / GRID) * width / sw).toInt()), y)
                    }
                }
                small[ty * sw + tx] = sum / (GRID * GRID)
            }
        }
        val sideways = rotation == 90 || rotation == 270
        val w = if (sideways) sh else sw
        val h = if (sideways) sw else sh
        val gray = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val source = when (rotation) {
                    90 -> (sh - 1 - x) * sw + y
                    180 -> (sh - 1 - y) * sw + (sw - 1 - x)
                    270 -> x * sw + (sw - 1 - y)
                    else -> y * sw + x
                }
                gray[y * w + x] = small[source].toByte()
            }
        }
        return LiveAlignment.Thumb(timeNs, w, h, gray)
    }

    private fun grey(r: Int, g: Int, b: Int) = (r * 77 + g * 150 + b * 29) shr 8
}
