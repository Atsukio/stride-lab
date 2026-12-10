package com.atsukio.runningcoach.ui

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.Preview
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Shutter priority for recording: lets auto exposure settle, then fixes a faster shutter ([speed] as in 1/[speed] s)
 * and raises the ISO to keep the same brightness, so a swinging foot isn't smeared across the frame. Metered once
 * per camera start, which suits a treadmill's steady indoor light. [speed] 0 leaves the camera on auto.
 */
@OptIn(ExperimentalCamera2Interop::class)
internal class FastShutter(private val speed: Int) {
    private val lock = Any()
    private var metered: Pair<Long, Int>? = null
    private var camera: Camera? = null
    private var frameNs = 0L
    private var applied = false
    private var framesSeen = 0

    private val callback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            synchronized(lock) {
                if (applied || metered != null) return
                val state = result.get(CaptureResult.CONTROL_AE_STATE)
                // Some cameras never report convergence; after a second or so, take what auto exposure has chosen.
                val settled = state == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                    state == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED || ++framesSeen > SETTLE_FRAMES
                if (!settled) return
                val exposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
                val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
                metered = exposure to iso
            }
            apply()
        }
    }

    /** Call before building the preview, so its capture results can be read. */
    fun attach(builder: Preview.Builder) {
        if (speed > 0) Camera2Interop.Extender(builder).setSessionCaptureCallback(callback)
    }

    /** Call once the camera is bound; [fps] is the rate being recorded. */
    fun bind(camera: Camera, fps: Int) {
        if (speed <= 0) return
        synchronized(lock) {
            this.camera = camera
            frameNs = 1_000_000_000L / fps
        }
        apply()
    }

    private fun apply() {
        val (camera, auto, frame) = synchronized(lock) {
            if (applied) return
            Triple(camera ?: return, metered ?: return, frameNs).also { applied = true }
        }
        val info = Camera2CameraInfo.from(camera.cameraInfo)
        val manual = info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
        val isoRange = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        if (!manual || isoRange == null) {
            Log.i(TAG, "This camera has no manual exposure; staying on auto")
            return
        }
        val plan = ShutterMath.plan(auto.first, auto.second, 1_000_000_000L / speed, isoRange.lower, isoRange.upper)
        if (plan == null) {
            Log.i(TAG, "Auto exposure is already 1/${1_000_000_000L / auto.first} s; staying on auto")
            return
        }
        val (exposure, iso) = plan
        Log.i(TAG, "Shutter 1/${1_000_000_000L / exposure} s at ISO $iso (auto chose 1/${1_000_000_000L / auto.first} s at ISO ${auto.second})")
        val options = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure)
            .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso)
            // With auto exposure off the camera no longer holds the frame rate itself.
            .setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, frame)
            .build()
        Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(options)
    }

    private companion object {
        const val TAG = "FastShutter"
        const val SETTLE_FRAMES = 60
    }
}

/** Exposure sums, kept apart from the camera so they can be tested. */
internal object ShutterMath {
    /**
     * Exposure time and ISO for a shutter of [targetNs], with the same brightness as auto exposure's [autoNs] at
     * [autoIso] (brightness goes with time x ISO). In dim light the ISO tops out at [maxIso] and the shutter is
     * as fast as that allows. Null when that wouldn't be faster than auto exposure already is.
     */
    fun plan(autoNs: Long, autoIso: Int, targetNs: Long, minIso: Int, maxIso: Int): Pair<Long, Int>? {
        val light = autoNs.toDouble() * autoIso
        val exposure = max(targetNs.toDouble(), light / maxIso).toLong()
        if (exposure >= autoNs) return null
        val iso = (light / exposure).roundToInt().coerceIn(minIso, maxIso)
        return exposure to iso
    }
}
