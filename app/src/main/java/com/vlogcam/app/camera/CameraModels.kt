package com.vlogcam.app.camera

import android.net.Uri
import androidx.camera.core.CameraInfo
import com.vlogcam.app.data.CaptureMode
import com.vlogcam.app.data.FlashMode
import com.vlogcam.app.data.FrameRate
import com.vlogcam.app.data.PhotoFormat
import com.vlogcam.app.data.VideoResolution

/**
 * One tappable lens button. Several lenses can share one [cameraInfo]: on a Pixel the
 * ultrawide and main sensors sit behind a single logical camera and are reached by zoom ratio,
 * which is also how the stock camera switches between them seamlessly.
 */
data class Lens(
    val key: String,
    val label: String,
    val description: String,
    val cameraInfo: CameraInfo,
    val cameraId: String,
    /** Zoom ratio to apply on [cameraInfo] when this lens is picked. */
    val zoomRatio: Float,
    /** Field of view relative to the main back camera; used for ordering and labels. */
    val equivalentZoom: Float,
    val facing: Int,
)

/** What the currently selected camera can actually do – the settings screen hides anything else. */
data class CameraCapabilities(
    val cameraName: String,
    val sdrResolutions: Set<VideoResolution> = emptySet(),
    val hdrResolutions: Set<VideoResolution> = emptySet(),
    val frameRates: Set<FrameRate> = setOf(FrameRate.FPS_30),
    val videoStabilization: Boolean = false,
    val previewStabilization: Boolean = false,
    val opticalStabilization: Boolean = false,
    val photoFormats: Set<PhotoFormat> = setOf(PhotoFormat.JPEG),
    val nightPhoto: Boolean = false,
    val hdrPhotoExtension: Boolean = false,
    val lowLightBoost: Boolean = false,
    val hasFlash: Boolean = false,
    val canDisableNoiseReduction: Boolean = false,
    val canDisableSharpening: Boolean = false,
    val physicalLenses: Int = 1,
) {
    val hdrVideo: Boolean get() = hdrResolutions.isNotEmpty()
}

sealed interface RecordingState {
    data object Idle : RecordingState
    data class Active(
        val durationNanos: Long,
        val paused: Boolean,
        val audioLevel: Float,
        val bytes: Long,
    ) : RecordingState
}

/** Present while LARP mode is on: recording the main camera with an ultrawide viewfinder. */
data class LarpState(
    /** False until the cameras are running. */
    val ready: Boolean = false,
    val mainLabel: String = "",
    /** False if the phone can't keep the ultrawide running during a take. */
    val liveUltrawide: Boolean = true,
    /** How much of the ultrawide's width the main camera covers at 1x. */
    val mainFraction: Float = 0.5f,
    val hasFlash: Boolean = false,
)

data class EngineState(
    val ready: Boolean = false,
    val backLenses: List<Lens> = emptyList(),
    val frontLenses: List<Lens> = emptyList(),
    val activeLensKey: String? = null,
    val mode: CaptureMode = CaptureMode.VIDEO,
    val capabilities: CameraCapabilities? = null,
    val recording: RecordingState = RecordingState.Idle,
    val zoomRatio: Float = 1f,
    val minZoom: Float = 1f,
    val maxZoom: Float = 1f,
    val exposureIndex: Int = 0,
    val exposureRange: IntRange = 0..0,
    val exposureStep: Float = 0f,
    val torchOn: Boolean = false,
    val flash: FlashMode = FlashMode.OFF,
    val night: Boolean = false,
    /** Short summary of what is really being captured, e.g. "4K · 60 · HDR". */
    val activeConfig: String = "",
    /** Settings that had to be relaxed because the hardware refused the combination. */
    val notice: String? = null,
    val lastMediaUri: Uri? = null,
    val captureCount: Int = 0,
    val capturing: Boolean = false,
    val aeAfLocked: Boolean = false,
    val larp: LarpState? = null,
    val error: String? = null,
) {
    val isRecording: Boolean get() = recording is RecordingState.Active
    val allLenses: List<Lens> get() = backLenses + frontLenses
    /** Zoom buttons that make sense for the main camera while the ultrawide is the viewfinder. */
    val larpLenses: List<Lens> get() = backLenses.filter { it.equivalentZoom == it.zoomRatio && it.zoomRatio >= 1f }
    val activeLens: Lens? get() = allLenses.firstOrNull { it.key == activeLensKey }
}
