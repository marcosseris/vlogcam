package com.vlogcam.app.camera

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.MediaActionSound
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.DynamicRange
import androidx.camera.core.ExtendableBuilder
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MeteringPoint
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.concurrent.futures.await
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.vlogcam.app.data.Bitrate
import com.vlogcam.app.data.CaptureMode
import com.vlogcam.app.data.FlashMode
import com.vlogcam.app.data.FrameRate
import com.vlogcam.app.data.PhotoFormat
import com.vlogcam.app.data.PhotoResolution
import com.vlogcam.app.data.Processing
import com.vlogcam.app.data.Stabilization
import com.vlogcam.app.data.VideoResolution
import com.vlogcam.app.data.VlogSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

private const val TAG = "VlogCam"
internal const val ALBUM = "DCIM/VlogCam"

/** Noise reduction and edge modes for a preset, or null where the phone's default should stand. */
internal fun processingModes(processing: Processing, still: Boolean, nr: Set<Int>, edge: Set<Int>): Pair<Int?, Int?> {
    fun pick(avail: Set<Int>, vararg prefs: Int): Int? = prefs.firstOrNull { it in avail }
    return when (processing) {
        // Leave video/preview to Google's tuned defaults; ask for the best still pipeline.
        Processing.PIXEL -> if (still) {
            pick(nr, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY) to pick(edge, CameraMetadata.EDGE_MODE_HIGH_QUALITY)
        } else null to null
        Processing.NATURAL -> pick(
            nr, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL, CameraMetadata.NOISE_REDUCTION_MODE_FAST,
        ) to pick(edge, CameraMetadata.EDGE_MODE_OFF, CameraMetadata.EDGE_MODE_FAST)
        Processing.OFF -> pick(
            nr, CameraMetadata.NOISE_REDUCTION_MODE_OFF, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL, CameraMetadata.NOISE_REDUCTION_MODE_FAST,
        ) to pick(edge, CameraMetadata.EDGE_MODE_OFF, CameraMetadata.EDGE_MODE_FAST)
    }
}

/** Bits per second to ask an encoder for, or null for the phone's default. */
internal fun targetBitrate(res: VideoResolution, bitrate: Bitrate, fps: Int): Int? {
    val base30 = when (bitrate) {
        Bitrate.STANDARD -> return null
        Bitrate.HIGH -> when (res) {
            VideoResolution.UHD -> 80
            VideoResolution.FHD -> 30
            VideoResolution.HD -> 15
        }
        Bitrate.MAX -> when (res) {
            VideoResolution.UHD -> 150
            VideoResolution.FHD -> 50
            VideoResolution.HD -> 25
        }
    }
    val mbps = (base30 * fps / 30.0).coerceAtMost(200.0)
    return (mbps * 1_000_000).toInt()
}

/**
 * Owns CameraX: picks lenses, binds the right use cases for the chosen mode and settings,
 * and drives recording / capture. All public methods must be called on the main thread.
 */
@SuppressLint("UnsafeOptInUsageError")
class CameraEngine(private val context: Context) {

    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val sound = MediaActionSound()

    private var provider: ProcessCameraProvider? = null
    private var extensions: ExtensionsManager? = null
    private var owner: LifecycleOwner? = null
    private var surfaceProvider: Preview.SurfaceProvider? = null

    private var camera: Camera? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var imageCapture: ImageCapture? = null
    private var recording: Recording? = null

    private var settings = VlogSettings()
    private var lensKey: String? = null
    private var lastBackLensKey: String? = null
    private var rotation = Surface.ROTATION_0

    private var zoomAnimator: ValueAnimator? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var larpCamera: LarpCamera? = null
    private var larpClosing = false
    private var larpSurface: Surface? = null
    private var cameraXClosing: LiveData<CameraState>? = null
    /** Shown after the next bind, which would otherwise clear it. */
    private var carriedNotice: String? = null

    // ---------------------------------------------------------------- lifecycle

    suspend fun start(lifecycleOwner: LifecycleOwner, initial: VlogSettings) {
        owner = lifecycleOwner
        settings = initial
        val p = ProcessCameraProvider.getInstance(context).await()
        provider = p
        extensions = runCatching { ExtensionsManager.getInstanceAsync(context, p).await() }
            .onFailure { Log.w(TAG, "Extensions unavailable", it) }
            .getOrNull()
        buildLenses(p)
        val last = withContext(Dispatchers.IO) { runCatching { queryLatestMedia() }.getOrNull() }
        _state.update { it.copy(ready = true, lastMediaUri = last ?: it.lastMediaUri) }
        bind()
    }

    fun attachPreview(sp: Preview.SurfaceProvider) {
        surfaceProvider = sp
        bind()
    }

    fun release() {
        stopZoomGlide()
        recording?.stop()
        recording = null
        _state.update { it.copy(larp = null) }
        larpCamera?.close { }
        provider?.unbindAll()
        sound.release()
    }

    // ---------------------------------------------------------------- lenses

    private fun cameraId(info: CameraInfo): String =
        runCatching { Camera2CameraInfo.from(info).cameraId }.getOrDefault(info.hashCode().toString())

    private fun zoomRange(info: CameraInfo): Pair<Float, Float> {
        val c2 = Camera2CameraInfo.from(info)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let {
                return it.lower to it.upper
            }
        }
        info.zoomState.value?.let { return it.minZoomRatio to it.maxZoomRatio }
        val max = c2.getCameraCharacteristic(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        return 1f to max
    }

    private fun buildLenses(p: ProcessCameraProvider) {
        val infos = p.availableCameraInfos
        val defaultBack = runCatching { p.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrNull()
        val defaultFront = runCatching { p.getCameraInfo(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrNull()
        val back = mutableListOf<Lens>()
        val front = mutableListOf<Lens>()

        fun addZoomLenses(info: CameraInfo, facing: Int, into: MutableList<Lens>, frontFacing: Boolean) {
            val id = cameraId(info)
            val (minZ, maxZ) = zoomRange(info)
            if (!frontFacing && minZ < 0.95f) {
                into += Lens("$id@uw", "", "Ultrawide", info, id, minZ, minZ, facing)
            }
            into += Lens("$id@1", if (frontFacing) "Selfie" else "", if (frontFacing) "Front" else "Main", info, id, 1f, 1f, facing)
            if (!frontFacing && maxZ >= 2f) {
                into += Lens("$id@2", "", "2x", info, id, 2f, 2f, facing)
            }
            if (frontFacing && minZ < 0.95f) {
                into += Lens("$id@uw", "Wide selfie", "Front wide", info, id, minZ, minZ, facing)
            }
        }

        defaultBack?.let { addZoomLenses(it, CameraSelector.LENS_FACING_BACK, back, false) }
        defaultFront?.let { addZoomLenses(it, CameraSelector.LENS_FACING_FRONT, front, true) }

        // Any other camera the phone exposes (separately listed ultrawide/tele, USB cameras…).
        val known = setOfNotNull(defaultBack?.let(::cameraId), defaultFront?.let(::cameraId))
        for (info in infos) {
            val id = cameraId(info)
            if (id in known) continue
            val ratio = info.intrinsicZoomRatio.takeIf { it > 0f } ?: 1f
            when (info.lensFacing) {
                CameraSelector.LENS_FACING_FRONT -> {
                    if (front.none { abs(it.equivalentZoom - ratio) < 0.1f * ratio }) {
                        front += Lens("$id@1", "Front ${front.size + 1}", "Front lens", info, id, 1f, ratio, info.lensFacing)
                    }
                }
                CameraSelector.LENS_FACING_EXTERNAL -> {
                    back += Lens("$id@1", "USB", "External camera", info, id, 1f, 100f, info.lensFacing)
                }
                else -> {
                    // Skip a lens the logical camera already reaches by zoom (e.g. ultrawide at 0.5x).
                    if (back.none { abs(it.equivalentZoom - ratio) < 0.12f * ratio }) {
                        back += Lens("$id@1", "", "Lens $id", info, id, 1f, ratio, info.lensFacing)
                    }
                }
            }
        }
        back.sortBy { it.equivalentZoom }
        front.sortBy { it.equivalentZoom }

        val initial = back.firstOrNull { it.zoomRatio == 1f && it.equivalentZoom == 1f } ?: back.firstOrNull() ?: front.firstOrNull()
        lensKey = initial?.key
        lastBackLensKey = back.firstOrNull { it.key == lensKey }?.key
        _state.update { it.copy(backLenses = back, frontLenses = front, activeLensKey = lensKey) }
    }

    private val currentLens: Lens? get() = _state.value.allLenses.firstOrNull { it.key == lensKey }

    // ---------------------------------------------------------------- capabilities

    private fun Quality.toResolution(): VideoResolution? = when (this) {
        Quality.UHD -> VideoResolution.UHD
        Quality.FHD -> VideoResolution.FHD
        Quality.HD -> VideoResolution.HD
        else -> null
    }

    private fun VideoResolution.toQuality(): Quality = when (this) {
        VideoResolution.UHD -> Quality.UHD
        VideoResolution.FHD -> Quality.FHD
        VideoResolution.HD -> Quality.HD
    }

    private fun capabilitiesFor(lens: Lens): CameraCapabilities {
        val info = lens.cameraInfo
        val c2 = Camera2CameraInfo.from(info)
        val video = runCatching { Recorder.getVideoCapabilities(info) }.getOrNull()
        val sdr = video?.getSupportedQualities(DynamicRange.SDR)?.mapNotNull { it.toResolution() }?.toSet().orEmpty()
        val hdr = if (video?.supportedDynamicRanges?.contains(DynamicRange.HLG_10_BIT) == true) {
            video.getSupportedQualities(DynamicRange.HLG_10_BIT).mapNotNull { it.toResolution() }.toSet()
        } else emptySet()

        val ranges = runCatching { info.supportedFrameRateRanges }.getOrDefault(emptySet())
        val fps = FrameRate.entries.filter { f -> ranges.any { it.upper == f.fps } }.toMutableSet()
        fps += FrameRate.FPS_30

        // OIS can be reported on the logical camera or only on its physical lenses.
        val physical = runCatching { info.physicalCameraInfos.toList() }.getOrDefault(emptyList())
        val ois = (listOf(info) + physical).any { ci ->
            runCatching {
                Camera2CameraInfo.from(ci).getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            }.getOrNull()?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        }
        val nr = c2.getCameraCharacteristic(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES).orEmptySet()
        val edge = c2.getCameraCharacteristic(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES).orEmptySet()

        val formats = runCatching { ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats }
            .getOrDefault(emptySet())
        val photoFormats = buildSet {
            add(PhotoFormat.JPEG)
            if (ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR in formats) add(PhotoFormat.ULTRA_HDR)
            if (ImageCapture.OUTPUT_FORMAT_RAW_JPEG in formats) add(PhotoFormat.RAW_JPEG)
        }
        val ext = extensions
        val selector = info.cameraSelector
        val name = when (lens.facing) {
            CameraSelector.LENS_FACING_FRONT -> "Front camera"
            CameraSelector.LENS_FACING_EXTERNAL -> "External camera"
            else -> "Rear camera"
        }

        return CameraCapabilities(
            cameraName = name,
            sdrResolutions = sdr,
            hdrResolutions = hdr,
            frameRates = fps,
            videoStabilization = video?.isStabilizationSupported == true,
            previewStabilization = runCatching { Preview.getPreviewCapabilities(info).isStabilizationSupported }.getOrDefault(false),
            opticalStabilization = ois,
            photoFormats = photoFormats,
            nightPhoto = runCatching { ext?.isExtensionAvailable(selector, ExtensionMode.NIGHT) == true }.getOrDefault(false),
            hdrPhotoExtension = runCatching { ext?.isExtensionAvailable(selector, ExtensionMode.HDR) == true }.getOrDefault(false),
            lowLightBoost = runCatching { info.isLowLightBoostSupported }.getOrDefault(false),
            hasFlash = info.hasFlashUnit(),
            canDisableNoiseReduction = CameraMetadata.NOISE_REDUCTION_MODE_OFF in nr || CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL in nr,
            canDisableSharpening = CameraMetadata.EDGE_MODE_OFF in edge,
            physicalLenses = runCatching { info.physicalCameraInfos.size }.getOrDefault(0).coerceAtLeast(1),
        )
    }

    private fun IntArray?.orEmptySet(): Set<Int> = this?.toSet().orEmpty()

    // ---------------------------------------------------------------- processing control

    /**
     * Applies the "Processing" preset straight onto the Camera2 capture requests. This is how the
     * app removes Google's noise reduction and sharpening – the HAL honours these per frame.
     */
    private fun <T> applyCamera2Options(builder: ExtendableBuilder<T>, info: CameraInfo, still: Boolean) {
        val ext = Camera2Interop.Extender(builder)
        val c2 = Camera2CameraInfo.from(info)
        val nr = c2.getCameraCharacteristic(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES).orEmptySet()
        val edge = c2.getCameraCharacteristic(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES).orEmptySet()

        val (nrMode, edgeMode) = processingModes(settings.processing, still, nr, edge)
        nrMode?.let { ext.setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, it) }
        edgeMode?.let { ext.setCaptureRequestOption(CaptureRequest.EDGE_MODE, it) }

        if (settings.processing == Processing.OFF) {
            // Turn off the "beautifying" colour/contrast tweaks some HALs apply on top.
            val effects = c2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS).orEmptySet()
            if (CameraMetadata.CONTROL_EFFECT_MODE_OFF in effects) {
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_EFFECT_MODE, CameraMetadata.CONTROL_EFFECT_MODE_OFF)
            }
        }

        val oisModes = (listOf(info) + runCatching { info.physicalCameraInfos.toList() }.getOrDefault(emptyList()))
            .flatMap { ci ->
                runCatching {
                    Camera2CameraInfo.from(ci).getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                }.getOrNull().orEmptySet()
            }.toSet()
        val ois = if (settings.opticalStabilization) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
        else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
        if (ois in oisModes) ext.setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, ois)
    }

    // ---------------------------------------------------------------- binding

    private data class VideoPlan(
        val res: VideoResolution,
        val fps: FrameRate,
        val hdr: Boolean,
        val stab: Stabilization,
    )

    private data class PhotoPlan(val extension: Int, val format: Int, val maxRes: Boolean)

    private fun bind() {
        val p = provider ?: return
        val lifecycleOwner = owner ?: return
        val sp = surfaceProvider ?: return
        if (recording != null || _state.value.larp != null || larpCamera != null) return
        val lens = currentLens ?: run {
            _state.update { it.copy(error = "No camera found on this device") }
            return
        }
        val caps = capabilitiesFor(lens)

        stopZoomGlide()
        camera?.cameraInfo?.zoomState?.removeObservers(lifecycleOwner)
        p.unbindAll()
        camera = null
        videoCapture = null
        imageCapture = null

        try {
            val (cam, summary, notice) = when (_state.value.mode) {
                CaptureMode.VIDEO -> bindVideo(p, lifecycleOwner, sp, lens, caps)
                CaptureMode.PHOTO -> bindPhoto(p, lifecycleOwner, sp, lens, caps)
            }
            camera = cam
            val carried = carriedNotice.also { carriedNotice = null }
            cam.cameraControl.setZoomRatio(lens.zoomRatio)
            cam.cameraInfo.zoomState.observe(lifecycleOwner) { z ->
                _state.update { it.copy(zoomRatio = z.zoomRatio, minZoom = z.minZoomRatio, maxZoom = z.maxZoomRatio) }
            }
            val exp = cam.cameraInfo.exposureState
            _state.update {
                it.copy(
                    capabilities = caps,
                    activeLensKey = lens.key,
                    activeConfig = summary,
                    notice = carried ?: notice,
                    error = null,
                    exposureIndex = exp.exposureCompensationIndex,
                    exposureRange = exp.exposureCompensationRange.lower..exp.exposureCompensationRange.upper,
                    exposureStep = exp.exposureCompensationStep.toFloat(),
                    torchOn = false,
                    aeAfLocked = false,
                    night = it.night && (if (it.mode == CaptureMode.VIDEO) caps.lowLightBoost else caps.nightPhoto),
                )
            }
            if (_state.value.mode == CaptureMode.VIDEO && _state.value.night) applyLowLightBoost(true)
        } catch (e: Exception) {
            Log.e(TAG, "Bind failed", e)
            _state.update { it.copy(capabilities = caps, error = "Couldn't open the camera: ${e.message}") }
        }
    }

    // CameraX clamps this to whatever range the hardware encoder supports.
    private fun bitrateFor(plan: VideoPlan): Int? = targetBitrate(plan.res, settings.bitrate, plan.fps.fps)

    private fun pickResolution(wanted: VideoResolution, supported: Set<VideoResolution>): VideoResolution {
        if (supported.isEmpty() || wanted in supported) return wanted
        return VideoResolution.entries.firstOrNull { it in supported && it.height <= wanted.height }
            ?: supported.maxBy { it.height }
    }

    private fun videoPlans(caps: CameraCapabilities): List<VideoPlan> {
        val s = settings
        val hdr = s.hdrVideo && caps.hdrVideo
        val stab = when (s.stabilization) {
            Stabilization.ENHANCED -> when {
                caps.previewStabilization -> Stabilization.ENHANCED
                caps.videoStabilization -> Stabilization.STANDARD
                else -> Stabilization.OFF
            }
            Stabilization.STANDARD -> if (caps.videoStabilization) Stabilization.STANDARD else Stabilization.OFF
            Stabilization.OFF -> Stabilization.OFF
        }
        var cur = VideoPlan(
            res = pickResolution(s.resolution, if (hdr) caps.hdrResolutions else caps.sdrResolutions),
            fps = if (s.frameRate in caps.frameRates) s.frameRate else FrameRate.FPS_30,
            hdr = hdr,
            stab = stab,
        )
        val plans = linkedSetOf(cur)
        // Relax in the order a vlogger would least mind: stabilisation strength, HDR, frame rate, stabilisation, resolution.
        if (cur.stab == Stabilization.ENHANCED && caps.videoStabilization) { cur = cur.copy(stab = Stabilization.STANDARD); plans += cur }
        if (cur.hdr) { cur = cur.copy(hdr = false, res = pickResolution(cur.res, caps.sdrResolutions)); plans += cur }
        if (cur.fps != FrameRate.FPS_30) { cur = cur.copy(fps = FrameRate.FPS_30); plans += cur }
        if (cur.stab != Stabilization.OFF) { cur = cur.copy(stab = Stabilization.OFF); plans += cur }
        for (r in VideoResolution.entries) if (r.height < cur.res.height) plans += cur.copy(res = r)
        return plans.toList()
    }

    private data class BindResult(val camera: Camera, val summary: String, val notice: String?)

    private fun bindVideo(
        p: ProcessCameraProvider, lifecycleOwner: LifecycleOwner, sp: Preview.SurfaceProvider,
        lens: Lens, caps: CameraCapabilities,
    ): BindResult {
        val plans = videoPlans(caps)
        var lastError: Exception? = null
        for ((index, plan) in plans.withIndex()) {
            try {
                val dynamicRange = if (plan.hdr) DynamicRange.HLG_10_BIT else DynamicRange.SDR
                val quality = plan.res.toQuality()
                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(quality)))
                    .setAspectRatio(AspectRatio.RATIO_16_9)
                    .apply { bitrateFor(plan)?.let { setTargetVideoEncodingBitRate(it) } }
                    .build()
                val fpsRange = Range(plan.fps.fps, plan.fps.fps)
                val vcBuilder = VideoCapture.Builder(recorder)
                    .setDynamicRange(dynamicRange)
                    .setTargetFrameRate(fpsRange)
                    .setMirrorMode(if (settings.mirrorFrontCamera) MirrorMode.MIRROR_MODE_ON_FRONT_ONLY else MirrorMode.MIRROR_MODE_OFF)
                    .setVideoStabilizationEnabled(plan.stab == Stabilization.STANDARD)
                    .setTargetRotation(rotation)
                applyCamera2Options(vcBuilder, lens.cameraInfo, still = false)
                val vc = vcBuilder.build()

                val previewBuilder = Preview.Builder()
                    .setResolutionSelector(previewSelector(AspectRatio.RATIO_16_9))
                    .setTargetFrameRate(fpsRange)
                    .setPreviewStabilizationEnabled(plan.stab == Stabilization.ENHANCED)
                applyCamera2Options(previewBuilder, lens.cameraInfo, still = false)
                val preview = previewBuilder.build().also { it.surfaceProvider = sp }

                val cam = p.bindToLifecycle(lifecycleOwner, lens.cameraInfo.cameraSelector, preview, vc)
                videoCapture = vc

                val actual = vc.resolutionInfo?.resolution
                val resLabel = when {
                    actual == null -> plan.res.label
                    minOf(actual.width, actual.height) >= 2160 -> "4K"
                    minOf(actual.width, actual.height) >= 1080 -> "1080p"
                    else -> "${minOf(actual.width, actual.height)}p"
                }
                val summary = buildString {
                    append(resLabel).append(" · ").append(plan.fps.label)
                    if (plan.hdr) append(" · HDR")
                }
                val notice = if (index == 0) null else describeFallback(plans.first(), plan)
                return BindResult(cam, summary, notice)
            } catch (e: Exception) {
                Log.w(TAG, "Video plan $plan rejected", e)
                lastError = e
                p.unbindAll()
            }
        }
        throw lastError ?: IllegalStateException("No supported video configuration")
    }

    private fun describeFallback(wanted: VideoPlan, used: VideoPlan): String {
        val dropped = buildList {
            if (wanted.res != used.res) add("${wanted.res.label} → ${used.res.label}")
            if (wanted.fps != used.fps) add("${wanted.fps.label} → ${used.fps.label} fps")
            if (wanted.hdr && !used.hdr) add("HDR off")
            if (wanted.stab != used.stab) add("stabilisation ${used.stab.label.lowercase()}")
        }
        return "This lens can't combine all your settings – using " + dropped.joinToString(", ")
    }

    private fun previewSelector(aspect: Int) = ResolutionSelector.Builder()
        .setAspectRatioStrategy(
            if (aspect == AspectRatio.RATIO_16_9) AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
            else AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY,
        )
        .build()

    private fun photoPlans(caps: CameraCapabilities, p: ProcessCameraProvider, lens: Lens): List<PhotoPlan> {
        val s = settings
        val ext = when {
            _state.value.night && caps.nightPhoto -> ExtensionMode.NIGHT
            s.processing == Processing.PIXEL && s.photoFormat != PhotoFormat.RAW_JPEG && caps.hdrPhotoExtension -> ExtensionMode.HDR
            else -> ExtensionMode.NONE
        }
        val wantedFormat = when (s.photoFormat) {
            PhotoFormat.JPEG -> ImageCapture.OUTPUT_FORMAT_JPEG
            PhotoFormat.ULTRA_HDR -> ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR
            PhotoFormat.RAW_JPEG -> ImageCapture.OUTPUT_FORMAT_RAW_JPEG
        }
        fun formatFor(extMode: Int): Int {
            val info = if (extMode == ExtensionMode.NONE) lens.cameraInfo else runCatching {
                p.getCameraInfo(extensions!!.getExtensionEnabledCameraSelector(lens.cameraInfo.cameraSelector, extMode))
            }.getOrNull() ?: return ImageCapture.OUTPUT_FORMAT_JPEG
            val supported = runCatching { ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats }.getOrDefault(emptySet())
            return if (wantedFormat in supported) wantedFormat else ImageCapture.OUTPUT_FORMAT_JPEG
        }
        val maxRes = s.photoResolution == PhotoResolution.MAX
        return linkedSetOf(
            PhotoPlan(ext, formatFor(ext), maxRes),
            PhotoPlan(ext, formatFor(ext), false),
            PhotoPlan(ext, ImageCapture.OUTPUT_FORMAT_JPEG, false),
            PhotoPlan(ExtensionMode.NONE, formatFor(ExtensionMode.NONE), maxRes),
            PhotoPlan(ExtensionMode.NONE, ImageCapture.OUTPUT_FORMAT_JPEG, false),
        ).toList()
    }

    private fun bindPhoto(
        p: ProcessCameraProvider, lifecycleOwner: LifecycleOwner, sp: Preview.SurfaceProvider,
        lens: Lens, caps: CameraCapabilities,
    ): BindResult {
        val plans = photoPlans(caps, p, lens)
        var lastError: Exception? = null
        for (plan in plans) {
            try {
                val selector = if (plan.extension == ExtensionMode.NONE) lens.cameraInfo.cameraSelector
                else extensions!!.getExtensionEnabledCameraSelector(lens.cameraInfo.cameraSelector, plan.extension)

                val icBuilder = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setOutputFormat(plan.format)
                    .setJpegQuality(100)
                    .setFlashMode(if (caps.hasFlash) _state.value.flash.toCameraX() else ImageCapture.FLASH_MODE_OFF)
                    .setTargetRotation(rotation)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                            .setAllowedResolutionMode(
                                if (plan.maxRes) ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE
                                else ResolutionSelector.PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION,
                            )
                            .build(),
                    )
                val previewBuilder = Preview.Builder().setResolutionSelector(previewSelector(AspectRatio.RATIO_4_3))
                if (plan.extension == ExtensionMode.NONE) {
                    applyCamera2Options(icBuilder, lens.cameraInfo, still = true)
                    applyCamera2Options(previewBuilder, lens.cameraInfo, still = false)
                }
                val ic = icBuilder.build()
                val preview = previewBuilder.build().also { it.surfaceProvider = sp }
                val useCases = arrayOf<UseCase>(preview, ic)
                val cam = p.bindToLifecycle(lifecycleOwner, selector, *useCases)
                imageCapture = ic

                val size = ic.resolutionInfo?.resolution
                val mp = size?.let { (it.width.toLong() * it.height / 1_000_000.0).let { v -> "%.0f MP".format(Locale.US, v) } }
                val summary = buildList {
                    mp?.let(::add)
                    add(
                        when (plan.format) {
                            ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR -> "Ultra HDR"
                            ImageCapture.OUTPUT_FORMAT_RAW_JPEG -> "RAW"
                            else -> "JPEG"
                        },
                    )
                    when (plan.extension) {
                        ExtensionMode.NIGHT -> add("Night")
                        ExtensionMode.HDR -> add("HDR+")
                    }
                }.joinToString(" · ")
                val notice = if (plan.format != plans.first().format && settings.photoFormat != PhotoFormat.JPEG) {
                    "${settings.photoFormat.label} isn't available with this lens/mode – saving JPEG"
                } else null
                return BindResult(cam, summary, notice)
            } catch (e: Exception) {
                Log.w(TAG, "Photo plan $plan rejected", e)
                lastError = e
                p.unbindAll()
            }
        }
        throw lastError ?: IllegalStateException("No supported photo configuration")
    }

    private fun FlashMode.toCameraX() = when (this) {
        FlashMode.OFF -> ImageCapture.FLASH_MODE_OFF
        FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
        FlashMode.ON -> ImageCapture.FLASH_MODE_ON
    }

    // ---------------------------------------------------------------- user actions

    fun updateSettings(new: VlogSettings) {
        val old = settings
        settings = new
        val displayOnly = old.copy(showGrid = new.showGrid, showLevel = new.showLevel) == new
        if (displayOnly) return
        if (_state.value.larp == null) bind()
        else if (old.processing != new.processing || old.opticalStabilization != new.opticalStabilization) restartLarp()
    }

    fun setMode(mode: CaptureMode) {
        if (_state.value.mode == mode || _state.value.isRecording || recording != null) return
        val wasLarp = _state.value.larp != null
        _state.update { it.copy(mode = mode, notice = null, larp = null) }
        if (wasLarp) leaveLarp() else bind()
    }

    fun selectLens(lens: Lens) {
        if (_state.value.larp != null) return glideZoom(lens.zoomRatio)
        val cur = currentLens
        if (lens.facing != CameraSelector.LENS_FACING_FRONT) lastBackLensKey = lens.key
        if (cur != null && cur.cameraId == lens.cameraId && camera != null) {
            lensKey = lens.key
            _state.update { it.copy(activeLensKey = lens.key) }
            glideZoom(lens.zoomRatio)
            return
        }
        if (recording != null) return
        lensKey = lens.key
        _state.update { it.copy(activeLensKey = lens.key) }
        bind()
    }

    fun flipCamera() {
        val st = _state.value
        if (st.larp != null) return
        val isFront = st.activeLens?.facing == CameraSelector.LENS_FACING_FRONT
        val target = if (isFront) {
            st.backLenses.firstOrNull { it.key == lastBackLensKey } ?: st.backLenses.firstOrNull { it.equivalentZoom == 1f } ?: st.backLenses.firstOrNull()
        } else {
            st.frontLenses.firstOrNull { it.zoomRatio == 1f } ?: st.frontLenses.firstOrNull()
        } ?: return
        selectLens(target)
    }

    /** Zooms smoothly to a lens button's preset. A pinch takes over straight away. */
    private fun glideZoom(target: Float) {
        val running = zoomAnimator?.takeIf { it.isRunning }
        val from = ln(running?.let { exp(it.animatedValue as Float) } ?: _state.value.zoomRatio)
        val to = ln(target)
        running?.cancel()
        // Animating the logarithm makes 0.5x to 1x feel as fast as 1x to 2x.
        zoomAnimator = ValueAnimator.ofFloat(from, to).apply {
            duration = (350 + 150 * abs(to - from)).toLong().coerceAtMost(800)
            interpolator = AccelerateDecelerateInterpolator()
            // Land exactly on the preset, free of rounding.
            addUpdateListener { applyZoom(if (it.animatedFraction >= 1f) target else exp(it.animatedValue as Float)) }
            start()
        }
    }

    private fun stopZoomGlide() {
        zoomAnimator?.cancel()
        zoomAnimator = null
    }

    fun setZoom(ratio: Float) {
        stopZoomGlide()
        applyZoom(ratio)
    }

    private fun applyZoom(ratio: Float) {
        val st = _state.value
        val target = ratio.coerceIn(st.minZoom, st.maxZoom)
        if (st.larp != null) {
            // Zooms the main camera's picture only; the ultrawide view always shows everything it sees.
            larpCamera?.setZoom(target)
            _state.update { it.copy(zoomRatio = target) }
        } else {
            camera?.cameraControl?.setZoomRatio(target)
        }
    }

    fun pinchZoom(scale: Float) = setZoom(_state.value.zoomRatio * scale)

    fun focusAt(point: MeteringPoint, lock: Boolean) {
        val cam = camera ?: return
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB,
        ).apply {
            if (lock) disableAutoCancel() else setAutoCancelDuration(5, TimeUnit.SECONDS)
        }.build()
        if (!cam.cameraInfo.isFocusMeteringSupported(action)) return
        cam.cameraControl.startFocusAndMetering(action)
        _state.update { it.copy(aeAfLocked = lock) }
    }

    fun unlockFocus() {
        camera?.cameraControl?.cancelFocusAndMetering()
        _state.update { it.copy(aeAfLocked = false) }
    }

    fun setExposure(index: Int) {
        val clamped = index.coerceIn(_state.value.exposureRange)
        val larp = larpCamera
        if (larp != null) larp.setExposure(clamped)
        else (camera ?: return).cameraControl.setExposureCompensationIndex(clamped)
        _state.update { it.copy(exposureIndex = clamped) }
    }

    fun toggleTorch() {
        val on = !_state.value.torchOn
        val larp = larpCamera
        if (larp != null) larp.setTorch(on)
        else (camera ?: return).cameraControl.enableTorch(on)
        _state.update { it.copy(torchOn = on) }
    }

    fun cycleFlash() {
        val next = when (_state.value.flash) {
            FlashMode.OFF -> FlashMode.AUTO
            FlashMode.AUTO -> FlashMode.ON
            FlashMode.ON -> FlashMode.OFF
        }
        imageCapture?.flashMode = next.toCameraX()
        _state.update { it.copy(flash = next) }
    }

    fun toggleNight() {
        val on = !_state.value.night
        _state.update { it.copy(night = on) }
        when (_state.value.mode) {
            CaptureMode.VIDEO -> applyLowLightBoost(on)
            CaptureMode.PHOTO -> bind()
        }
    }

    private fun applyLowLightBoost(on: Boolean) {
        val cam = camera ?: return
        val future = runCatching { cam.cameraControl.enableLowLightBoostAsync(on) }.getOrNull() ?: return
        future.addListener({
            val failed = runCatching { future.get() }.isFailure
            if (failed && on) {
                _state.update { it.copy(night = false, notice = "Low-light boost isn't available with the current frame rate / HDR") }
            }
        }, mainExecutor)
    }

    fun setTargetRotation(r: Int) {
        rotation = r
        imageCapture?.targetRotation = r
        if (recording == null) videoCapture?.targetRotation = r
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    // ---------------------------------------------------------------- LARP (record the main camera, watch the ultrawide)

    /** Turns LARP mode on or off. Recording still waits for the shutter. */
    fun toggleLarp() {
        if (_state.value.isRecording || provider == null) return
        stopZoomGlide()
        if (_state.value.larp != null) {
            _state.update { it.copy(larp = null) }
            leaveLarp()
            return
        }
        // CameraX and LARP can't hold the camera at the same time.
        owner?.let { camera?.cameraInfo?.zoomState?.removeObservers(it) }
        cameraXClosing = camera?.cameraInfo?.cameraState
        provider?.unbindAll()
        camera = null
        videoCapture = null
        imageCapture = null
        _state.update {
            it.copy(
                larp = LarpState(),
                mode = CaptureMode.VIDEO,
                notice = null,
                error = null,
                activeConfig = "",
                zoomRatio = 1f,
                minZoom = 1f,
                maxZoom = _state.value.larpLenses.maxOfOrNull { l -> zoomRange(l.cameraInfo).second } ?: 1f,
                exposureIndex = 0,
                exposureRange = 0..0,
                torchOn = false,
                night = false,
                aeAfLocked = false,
            )
        }
    }

    /** The ultrawide viewfinder is on screen (again) at the size LARP wants. */
    fun attachLarpPreview(surface: Surface) {
        larpSurface = surface
        openLarp()
    }

    /** Its surface is going away, either because LARP was turned off or the app went to the background. */
    fun detachLarpPreview() {
        larpSurface = null
        restartLarp()
    }

    /** Where to show the main camera during a take when the ultrawide can't stay on. Null when that view goes away. */
    fun setLarpMainView(surface: Surface?, size: Size) {
        larpCamera?.setMainView(surface, size)
    }

    /** Closes the cameras; they come straight back if LARP is still on and its viewfinder is on screen. */
    private fun restartLarp() {
        _state.update { it.copy(larp = it.larp?.copy(ready = false), torchOn = false, exposureIndex = 0) }
        closeLarp()
    }

    private fun openLarp() {
        val surface = larpSurface ?: return
        whenCameraXClosed {
            if (_state.value.larp == null || larpSurface !== surface || larpCamera != null) return@whenCameraXClosed
            larpCamera = LarpCamera(context, mainExecutor, larpListener).also {
                it.open(surface, _state.value.larpLenses.firstOrNull()?.cameraId, settings.processing, settings.opticalStabilization, _state.value.zoomRatio)
            }
        }
    }

    /** Runs [block] once CameraX has let go of the camera, or after two seconds if it never says so. */
    private fun whenCameraXClosed(block: () -> Unit) {
        val live = cameraXClosing ?: return block()
        cameraXClosing = null
        var done = false
        lateinit var observer: Observer<CameraState>
        fun finish() {
            if (done) return
            done = true
            live.removeObserver(observer)
            block()
        }
        observer = Observer { if (it.type == CameraState.Type.CLOSED) finish() }
        mainHandler.postDelayed({ finish() }, 2000)
        live.observeForever(observer)
    }

    private fun closeLarp() {
        val cam = larpCamera ?: return
        if (larpClosing) return
        larpClosing = true
        cam.close {
            larpCamera = null
            larpClosing = false
            // Whatever the user did while it was closing decides what opens next.
            if (_state.value.larp != null) openLarp() else bind()
        }
    }

    private fun leaveLarp() {
        if (larpCamera == null) bind() else closeLarp()
    }

    private val larpListener = object : LarpCamera.Listener {
        override fun onReady(ready: LarpCamera.Ready) {
            val plan = ready.plan
            val asked = LarpPlan.LADDER.first()
            _state.update {
                val wasReady = it.larp?.ready == true
                it.copy(
                    larp = it.larp?.copy(
                        ready = true,
                        mainLabel = plan.label,
                        liveUltrawide = ready.liveUltrawide,
                        mainFraction = ready.mainFraction,
                        hasFlash = ready.hasFlash,
                    ),
                    activeConfig = "${plan.res.label} · ${plan.fps}",
                    exposureRange = ready.exposureRange,
                    exposureStep = ready.exposureStep,
                    notice = when {
                        wasReady -> it.notice
                        plan != asked -> "This phone can't record ${asked.label} in LARP – using ${plan.label}"
                        !ready.liveUltrawide ->
                            "The ultrawide slows this phone below 60 fps, so you'll see the main camera while recording"
                        else -> it.notice
                    },
                )
            }
        }

        override fun onRecording(durationNanos: Long, audioLevel: Float, bytes: Long) =
            _state.update { it.copy(recording = RecordingState.Active(durationNanos, false, audioLevel, bytes)) }

        override fun onRecorded(result: TakeResult, plan: LarpPlan, cameraFps: Float) {
            _state.update {
                it.copy(
                    recording = RecordingState.Idle,
                    lastMediaUri = result.uri ?: it.lastMediaUri,
                    captureCount = it.captureCount + if (result.uri != null) 1 else 0,
                    notice = when {
                        result.error != null -> "Recording problem: ${result.error}"
                        result.fps < plan.fps * 0.9f -> "Saved, but at %.0f of %d fps. ".format(Locale.US, result.fps, plan.fps) +
                            if (cameraFps < plan.fps * 0.9f) "The camera only ran at %.0f fps, so the next take will ask less of it.".format(Locale.US, cameraFps)
                            else "The camera ran at %.0f fps, but encoding fell behind.".format(Locale.US, cameraFps)
                        else -> it.notice
                    },
                )
            }
        }

        override fun onFailed(message: String) {
            carriedNotice = message
            _state.update { it.copy(larp = null) }
            leaveLarp()
        }
    }

    // ---------------------------------------------------------------- capture

    fun shutter() {
        if (_state.value.larp != null) {
            val cam = larpCamera ?: return
            if (_state.value.isRecording) {
                cam.stopRecording()
            } else if (_state.value.larp?.ready == true) {
                cam.startRecording("VLOG_${timestamp()}", rotation, settings.recordAudio && micGranted())
            }
            return
        }
        when (_state.value.mode) {
            CaptureMode.VIDEO -> if (recording == null) startRecording() else stopRecording()
            CaptureMode.PHOTO -> takePhoto()
        }
    }

    private fun timestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun micGranted() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        val vc = videoCapture ?: return
        val name = "VLOG_${timestamp()}"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, ALBUM)
        }
        val output = MediaStoreOutputOptions.Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values)
            .build()
        var pending = vc.output.prepareRecording(context, output)
        if (settings.recordAudio && micGranted()) pending = pending.withAudioEnabled()

        if (CameraInfo.mustPlayShutterSound()) sound.play(MediaActionSound.START_VIDEO_RECORDING)
        recording = pending.start(mainExecutor) { event ->
            when (event) {
                is VideoRecordEvent.Start -> _state.update {
                    it.copy(recording = RecordingState.Active(0, false, 0f, 0))
                }
                is VideoRecordEvent.Status -> _state.update {
                    val stats = event.recordingStats
                    val amp = stats.audioStats.audioAmplitude.takeIf { a -> a >= 0 }?.toFloat() ?: 0f
                    val prev = it.recording as? RecordingState.Active
                    it.copy(
                        recording = RecordingState.Active(
                            durationNanos = stats.recordedDurationNanos,
                            paused = prev?.paused ?: false,
                            audioLevel = amp,
                            bytes = stats.numBytesRecorded,
                        ),
                    )
                }
                is VideoRecordEvent.Pause -> _state.update {
                    (it.recording as? RecordingState.Active)?.let { r -> it.copy(recording = r.copy(paused = true)) } ?: it
                }
                is VideoRecordEvent.Resume -> _state.update {
                    (it.recording as? RecordingState.Active)?.let { r -> it.copy(recording = r.copy(paused = false)) } ?: it
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    val ok = !event.hasError() || event.error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE
                    val uri = event.outputResults.outputUri.takeIf { it != Uri.EMPTY }
                    _state.update {
                        it.copy(
                            recording = RecordingState.Idle,
                            lastMediaUri = if (ok && uri != null) uri else it.lastMediaUri,
                            captureCount = it.captureCount + if (ok) 1 else 0,
                            notice = if (ok) it.notice else "Recording failed (error ${event.error})",
                        )
                    }
                    // Rotation may have changed while recording.
                    videoCapture?.targetRotation = rotation
                }
            }
        }
    }

    private fun stopRecording() {
        if (CameraInfo.mustPlayShutterSound()) sound.play(MediaActionSound.STOP_VIDEO_RECORDING)
        recording?.stop()
    }

    fun togglePause() {
        val rec = recording ?: return
        val active = _state.value.recording as? RecordingState.Active ?: return
        if (active.paused) rec.resume() else rec.pause()
    }

    private fun takePhoto() {
        val ic = imageCapture ?: return
        if (_state.value.capturing) return
        val name = "VLOG_${timestamp()}"
        fun options(mime: String, suffix: String): ImageCapture.OutputFileOptions {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name + suffix)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, ALBUM)
            }
            return ImageCapture.OutputFileOptions.Builder(
                context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values,
            ).build()
        }
        _state.update { it.copy(capturing = true) }
        sound.play(MediaActionSound.SHUTTER_CLICK)

        val callback = object : ImageCapture.OnImageSavedCallback {
            override fun onCaptureStarted() {
                _state.update { it.copy(captureCount = it.captureCount + 1) }
            }

            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                val isRaw = output.imageFormat == ImageFormat.RAW_SENSOR
                _state.update {
                    it.copy(
                        capturing = false,
                        lastMediaUri = if (!isRaw) output.savedUri ?: it.lastMediaUri else it.lastMediaUri,
                    )
                }
            }

            override fun onError(exception: ImageCaptureException) {
                Log.e(TAG, "Capture failed", exception)
                _state.update { it.copy(capturing = false, notice = "Photo failed: ${exception.message}") }
            }
        }

        if (ic.outputFormat == ImageCapture.OUTPUT_FORMAT_RAW_JPEG) {
            ic.takePicture(options("image/x-adobe-dng", ".dng"), options("image/jpeg", ".jpg"), mainExecutor, callback)
        } else {
            ic.takePicture(options("image/jpeg", ".jpg"), mainExecutor, callback)
        }
    }

    /** Newest photo or video this app saved, for the gallery thumbnail. */
    private fun queryLatestMedia(): Uri? {
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE)
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.MIME_TYPE} != ?"
        val args = arrayOf("$ALBUM%", "image/x-adobe-dng")
        context.contentResolver.query(
            collection, projection, selection, args, "${MediaStore.MediaColumns.DATE_ADDED} DESC",
        )?.use { c ->
            if (c.moveToFirst()) {
                val id = c.getLong(0)
                val type = c.getInt(1)
                val base = if (type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO) {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                } else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                return ContentUris.withAppendedId(base, id)
            }
        }
        return null
    }
}
