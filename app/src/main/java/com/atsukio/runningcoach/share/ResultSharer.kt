package com.atsukio.runningcoach.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.system.Os
import androidx.core.content.FileProvider
import com.atsukio.runningcoach.analysis.Feedback
import com.atsukio.runningcoach.analysis.PoseTrack
import com.atsukio.runningcoach.data.Session
import com.atsukio.runningcoach.ui.landingAnnotation
import com.atsukio.runningcoach.ui.videoFrameBitmap
import java.io.File
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shares a result through Android's share sheet. The app has no internet access: the person picks the
 * app it goes to, and only that app gets read access to the files, through a [FileProvider] link.
 */
object ResultSharer {

    /**
     * What to send besides the summary image: the landing at [landingIndex], the clip itself, the clip with the
     * skeleton drawn on ([overlayVideo]) and a written PDF [report].
     */
    class Options(
        val landingIndex: Int?,
        val includeVideo: Boolean,
        val overlayVideo: Boolean = false,
        val report: Boolean = false,
    )

    /**
     * Renders the image, copies the files to share and returns the share-sheet intent. Slow (the overlay video
     * takes about as long as the clip): call off the main thread. [onProgress] reports 0..1 for the video.
     */
    suspend fun prepare(
        context: Context,
        session: Session,
        feedback: List<Feedback>,
        pose: PoseTrack?,
        video: File,
        options: Options,
        onProgress: (Float) -> Unit = {},
    ): Intent {
        val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(session.createdAt))
        val metrics = session.metrics
        val landing = if (metrics == null) null else options.landingIndex?.let { index ->
            val frame = metrics.contactFrames.getOrNull(index) ?: return@let null
            val aspect = session.videoWidth.toFloat() / session.videoHeight.coerceAtLeast(1)
            videoFrameBitmap(video, frame / session.playbackFps.toDouble(), aspect, maxSide = 1080)?.let {
                LandingStill(it, pose?.let { track -> landingAnnotation(track, metrics, frame) }, index + 1, metrics.contactFrames.size)
            }
        }
        val image = ShareCard.render(context, session, feedback, date, landing)

        // Only the latest share is kept; anything older is cleared first.
        val dir = File(context.cacheDir, SHARE_DIR).apply {
            deleteRecursively()
            mkdirs()
        }
        val name = "stride-lab-" + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date(session.createdAt))
        val files = mutableListOf<File>()
        try {
            val png = File(dir, "$name.png")
            png.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            files += png
            if (options.includeVideo && video.exists()) files += linkOrCopy(video, File(dir, "$name.mp4"))
            if (options.report) {
                val pdf = File(dir, "$name-report.pdf")
                ReportPdf.write(pdf, session, feedback, date, reportStills(session, pose, video))
                files += pdf
            }
            if (options.overlayVideo && video.exists() && pose != null && metrics != null) {
                val overlay = File(dir, "$name-skeleton.mp4")
                OverlayVideoExporter.export(video, pose, metrics, session.playbackFps, overlay, onProgress)
                files += overlay
            }
        } catch (t: Throwable) {
            // A failed or cancelled share would otherwise leave a copy of the clip in cache until the next one.
            dir.deleteRecursively()
            throw t
        }

        val authority = "${context.packageName}.share"
        val uris = files.map { FileProvider.getUriForFile(context, authority, it) }
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uris.first())
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList<Uri>(uris))
            }
        }
        send.putExtra(Intent.EXTRA_TEXT, ShareSummary.text(session, feedback, date))
        send.putExtra(Intent.EXTRA_SUBJECT, "My running form, $date")
        send.clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, "Share your results")
    }

    /**
     * Puts [source] at [dest] as a hard link, which is instant and takes no space, and copies it when the
     * link is refused (another filesystem, or a security policy). Deleting the link leaves the clip intact.
     */
    internal fun linkOrCopy(source: File, dest: File, link: (String, String) -> Unit = Os::link): File {
        dest.delete()
        try {
            link(source.path, dest.path)
        } catch (e: Exception) {
            dest.delete()
            source.copyTo(dest)
        }
        return dest
    }

    /** Up to three landings spread across the clip, for the report. Empty when the video is gone. */
    private fun reportStills(session: Session, pose: PoseTrack?, video: File): List<LandingStill> {
        val metrics = session.metrics ?: return emptyList()
        val frames = metrics.contactFrames
        if (!video.exists() || frames.isEmpty()) return emptyList()
        val aspect = session.videoWidth.toFloat() / session.videoHeight.coerceAtLeast(1)
        val picks = if (frames.size <= 3) frames.indices.toList() else listOf(frames.size / 4, frames.size / 2, frames.size * 3 / 4)
        return picks.distinct().mapNotNull { index ->
            val frame = frames[index]
            videoFrameBitmap(video, frame / session.playbackFps.toDouble(), aspect, maxSide = 720)?.let {
                LandingStill(it, pose?.let { track -> landingAnnotation(track, metrics, frame) }, index + 1, frames.size)
            }
        }
    }

    private const val SHARE_DIR = "shared"
}
