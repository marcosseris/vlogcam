package com.vlogcam.app.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.MediaCodec
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.vlogcam.app.data.Bitrate
import com.vlogcam.app.data.Processing
import com.vlogcam.app.data.VideoResolution
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

private const val TAG = "VlogCam"

/** What the main camera records in LARP mode. */
internal data class LarpPlan(val res: VideoResolution, val fps: Int) {
    val label get() = "${res.label}$fps"

    companion object {
        /** What LARP is for, then what to settle for if the phone refuses it. */
        val LADDER = listOf(
            LarpPlan(VideoResolution.UHD, 60),
            LarpPlan(VideoResolution.UHD, 30),
            LarpPlan(VideoResolution.FHD, 30),
        )
    }
}

/** How the ultrawide viewfinder behaves during a take, best first. Running that lens can slow the main one down. */
internal enum class WideView {
    /** Live on every frame. */
    FULL,
    /** Live at half the recording's frame rate. */
    HALF,
    /** Off, leaving the phone free to run the main camera alone. */
    OFF,
}

/** Width of a lens's 16:9 picture at a distance of 1. The ratio of two of these is their relative framing. */
internal fun frameWidth(sensorWidth: Float, sensorHeight: Float, focalLength: Float): Float =
    minOf(sensorWidth, sensorHeight * 16f / 9f) / focalLength

/**
 * Records the main lens while showing the ultrawide. CameraX can't use two rear lenses at once, so this
 * talks to Camera2 directly: one logical camera is opened and each output is pinned to a physical lens.
 *
 * Use once: [open], any number of takes, then [close]. Listener calls arrive on the main thread.
 */
internal class LarpCamera(
    private val context: Context,
    private val mainExecutor: Executor,
    private val listener: Listener,
) {
    data class Ready(
        val plan: LarpPlan,
        /** Whether the ultrawide view stays live during a take. */
        val liveUltrawide: Boolean,
        /** Main lens framing as a fraction of the ultrawide's, at 1x. */
        val mainFraction: Float,
        val hasFlash: Boolean,
        val exposureRange: IntRange,
        val exposureStep: Float,
    )

    interface Listener {
        fun onReady(ready: Ready)
        fun onRecording(durationNanos: Long, audioLevel: Float, bytes: Long)
        /** @param cameraFps rate the camera itself ran at, to tell a slow camera from a slow encoder. */
        fun onRecorded(result: TakeResult, plan: LarpPlan, cameraFps: Float)
        /** LARP can't go on. The receiver should [close] this. */
        fun onFailed(message: String)
    }

    private class Rig(
        val cameraId: String,
        val main: String,
        val ultrawide: String,
        val chars: CameraCharacteristics,
        val mainFraction: Float,
        val plans: List<LarpPlan>,
    )

    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("larp-camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }

    private lateinit var rig: Rig
    private lateinit var previewSurface: Surface
    private lateinit var processing: Processing
    private var ois = true

    private var device: CameraDevice? = null
    private var closingDevice: CameraDevice? = null
    private var opening = false
    private var session: CameraCaptureSession? = null
    private var recorder: LarpRecorder? = null
    private var renderer: CropRenderer? = null
    private var planIndex = 0
    private var recording = false
    private var cameraRate = RateMeter()

    /** Running both lenses briefly before the first take, to see whether they really reach the plan's rate. */
    private var probing = false
    private var wideView = WideView.FULL
    private var stopping = false
    private var closing = false
    private var failed = false
    private var onClosed: (() -> Unit)? = null

    /** Shutter pressed while the session was being rebuilt after the last take. */
    private var queuedStart: (() -> Unit)? = null

    /** Bumped whenever a session is replaced, so late callbacks from the old one are ignored. */
    private var generation = 0

    private var exposure = 0
    private var torch = false
    private var zoom = 1f

    private fun notify(block: Listener.() -> Unit) = mainExecutor.execute { listener.block() }

    private fun fail(message: String) {
        if (failed || closing) return
        failed = true
        notify { onFailed(message) }
    }

    // ---------------------------------------------------------------- opening

    @SuppressLint("MissingPermission")
    fun open(preview: Surface, cameraId: String?, processing: Processing, ois: Boolean, zoom: Float) = handler.post {
        previewSurface = preview
        this.processing = processing
        this.ois = ois
        this.zoom = zoom
        try {
            rig = findRig(cameraId) ?: return@post fail("This phone doesn't let apps use the main and ultrawide cameras together")
            openDevice()
        } catch (e: Exception) {
            Log.e(TAG, "LARP open failed", e)
            opening = false
            fail("Couldn't start LARP: ${e.message}")
        }
    }

    private fun findRig(preferred: String?): Rig? {
        val ids = (listOfNotNull(preferred) + manager.cameraIdList).distinct()
        return ids.firstNotNullOfOrNull { id -> runCatching { rigFor(id) }.getOrNull() }
    }

    private fun rigFor(id: String): Rig? {
        val chars = manager.getCameraCharacteristics(id)
        if (chars[CameraCharacteristics.LENS_FACING] != CameraMetadata.LENS_FACING_BACK) return null
        val widths = chars.physicalCameraIds.mapNotNull { pid ->
            widthOf(manager.getCameraCharacteristics(pid))?.let { pid to it }
        }
        if (widths.size < 2) return null
        val ultrawide = widths.maxBy { it.second }
        // A logical camera describes itself with its default (1x) lens.
        val logical = widthOf(chars) ?: return null
        val main = widths.filter { it.first != ultrawide.first }.minBy { kotlin.math.abs(it.second - logical) }
        val fraction = main.second / ultrawide.second
        if (fraction > 0.9f) return null

        fun supports(pid: String, res: VideoResolution, fps: Int): Boolean {
            val map = manager.getCameraCharacteristics(pid)[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP] ?: return false
            val size = Size(res.width, res.height)
            if (map.getOutputSizes(MediaCodec::class.java)?.contains(size) != true) return false
            val fastest = map.getOutputMinFrameDuration(MediaCodec::class.java, size)
            Log.i(TAG, "Lens $pid: $size at up to ${if (fastest > 0) 1_000_000_000L / fastest else 0} fps")
            return fastest == 0L || fastest <= 1_050_000_000L / fps
        }
        val rates = chars[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES].orEmpty()
        val plans = LarpPlan.LADDER.filter {
            Range(it.fps, it.fps) in rates && supports(main.first, it.res, it.fps)
        }
        if (plans.isEmpty()) return null
        Log.i(TAG, "LARP on camera $id: main ${main.first}, ultrawide ${ultrawide.first}, fraction $fraction, plans $plans")
        return Rig(id, main.first, ultrawide.first, chars, fraction, plans)
    }

    private fun widthOf(c: CameraCharacteristics): Float? {
        val physical = c[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE] ?: return null
        val pixels = c[CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE] ?: return null
        val active = c[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: return null
        val focal = c[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull()?.takeIf { it > 0f } ?: return null
        return frameWidth(
            physical.width * active.width() / pixels.width,
            physical.height * active.height() / pixels.height,
            focal,
        )
    }

    @SuppressLint("MissingPermission")
    private fun openDevice() {
        opening = true
        manager.openCamera(rig.cameraId, executor, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                opening = false
                device = camera
                if (closing) shutDown() else configure()
            }

            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                lost("Another app took the camera")
            }

            override fun onError(camera: CameraDevice, error: Int) {
                Log.e(TAG, "LARP camera error $error on plan ${rig.plans.getOrNull(planIndex)}")
                camera.close()
                lost("The camera stopped (error $error)", retryLower = error == ERROR_CAMERA_DEVICE)
            }

            override fun onClosed(camera: CameraDevice) {
                if (closing && camera === closingDevice) reportClosed()
            }
        })
    }

    /** The device is gone. Some phones only discover a combination is too much once it runs, so step down and retry. */
    private fun lost(message: String, retryLower: Boolean = false) {
        if (device == null && !opening) return // Already shut down.
        opening = false
        device = null
        session = null
        generation++
        if (recording) recorder?.stop() else releaseOutputs()
        if (closing) {
            if (!recording) reportClosed()
            return
        }
        if (retryLower && !recording && planIndex + 1 < rig.plans.size) {
            planIndex++
            runCatching { openDevice() }.onFailure { opening = false; fail(message) }
        } else {
            fail(message)
        }
    }

    // ---------------------------------------------------------------- session

    /** Sets up the best plan from [planIndex] down that the phone accepts. */
    private fun configure() {
        val camera = device ?: return
        val gen = ++generation
        probing = false
        while (planIndex < rig.plans.size) {
            val plan = rig.plans[planIndex]
            if (plan in tooFast) {
                planIndex++
                continue
            }
            try {
                val size = Size(plan.res.width, plan.res.height)
                val rec = LarpRecorder(context, FeedSpec(size, plan.fps, targetBitrate(plan.res, Bitrate.MAX, plan.fps)!!))
                recorder = rec
                val crop = CropRenderer(size, rec.surface).also { it.zoom = zoom }
                renderer = crop
                val outputs = listOf(
                    OutputConfiguration(previewSurface).apply { setPhysicalCameraId(rig.ultrawide) },
                    OutputConfiguration(crop.input).apply { setPhysicalCameraId(rig.main) },
                )
                val config = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor, sessionCallback(gen, plan))
                // Declaring the frame rate up front lets the camera pick the right sensor mode straight away.
                config.sessionParameters = request(camera, plan).build()
                val supported = try {
                    camera.isSessionConfigurationSupported(config)
                } catch (_: UnsupportedOperationException) {
                    true // The phone can't say, so just try.
                }
                if (supported) {
                    camera.createCaptureSession(config)
                    return
                }
                Log.w(TAG, "LARP plan $plan not supported")
            } catch (e: Exception) {
                Log.w(TAG, "LARP plan $plan rejected", e)
            }
            releaseOutputs()
            planIndex++
        }
        fail("This phone can't use the main and ultrawide cameras at the same time")
    }

    private fun sessionCallback(gen: Int, plan: LarpPlan) = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(s: CameraCaptureSession) {
            if (gen != generation || closing) return
            session = s
            try {
                val known = proven[plan]
                if (plan.fps > 30 && known == null) return probe(gen, plan, WideView.FULL)
                wideView = known ?: WideView.FULL
                updateRequest(announce = true)
            } catch (e: Exception) {
                Log.w(TAG, "LARP preview failed", e)
                return fail("Couldn't start LARP: ${e.message}")
            }
            queuedStart?.also { queuedStart = null }?.invoke()
        }

        override fun onConfigureFailed(s: CameraCaptureSession) {
            if (gen != generation || closing) return
            Log.w(TAG, "LARP plan $plan failed to configure")
            releaseOutputs()
            planIndex++
            configure()
        }
    }

    /**
     * Phones can accept 60 fps from two lenses and then quietly run at 30. Better to find out before a take,
     * so this briefly runs the cameras as a take would, asking less of the ultrawide until they keep up.
     */
    private fun probe(gen: Int, plan: LarpPlan, view: WideView) {
        probing = true
        wideView = view
        cameraRate = RateMeter(skipUs = 600_000)
        updateRequest()
        handler.postDelayed({
            if (gen != generation || closing || !probing) return@postDelayed
            val fps = cameraRate.fps()
            Log.i(TAG, "LARP probe of $plan with ultrawide view $view ran at $fps fps")
            val next = WideView.entries.getOrNull(view.ordinal + 1)
            try {
                if (fps >= plan.fps * 0.9f) {
                    probing = false
                    proven[plan] = view
                    updateRequest(announce = true)
                    queuedStart?.also { queuedStart = null }?.invoke()
                } else if (next != null) {
                    probe(gen, plan, next)
                } else {
                    tooFast += plan
                    rebuild()
                }
            } catch (e: Exception) {
                fail("Couldn't start LARP: ${e.message}")
            }
        }, 1600)
    }

    /** Replaces the session, moving down to a slower plan if this one turned out too fast. */
    private fun rebuild() {
        session?.close()
        session = null
        releaseOutputs()
        configure()
    }

    private fun request(camera: CameraDevice, plan: LarpPlan): CaptureRequest.Builder {
        val c = rig.chars
        fun supported(key: CameraCharacteristics.Key<IntArray>) = c[key]?.toSet().orEmpty()
        return camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(plan.fps, plan.fps))
            if (CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO in supported(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)) {
                set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            }
            // Electronic stabilisation would shift each picture on its own and make the framing guide wrong.
            set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            val oisMode = if (ois) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
            if (oisMode in supported(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)) {
                set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, oisMode)
            }
            val (nr, edge) = processingModes(
                processing, still = false,
                supported(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES),
                supported(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES),
            )
            nr?.let { set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
            edge?.let { set(CaptureRequest.EDGE_MODE, it) }
            set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposure)
            if (c[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true) {
                set(CaptureRequest.FLASH_MODE, if (torch) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF)
            }
        }
    }

    private fun updateRequest(announce: Boolean = false) {
        val s = session ?: return
        val camera = device ?: return
        val plan = rig.plans[planIndex]
        val gen = generation
        val takingFrames = recording && !stopping
        val running = takingFrames || probing
        fun frame(wide: Boolean, main: Boolean) = request(camera, plan).apply {
            if (wide) addTarget(previewSurface)
            if (main) renderer?.let { addTarget(it.input) }
        }.build()
        val frames = when {
            !running -> listOf(frame(wide = true, main = false))
            wideView == WideView.FULL -> listOf(frame(wide = true, main = true))
            wideView == WideView.HALF -> listOf(frame(wide = true, main = true), frame(wide = false, main = true))
            else -> listOf(frame(wide = false, main = true))
        }
        var announced = !announce
        s.setRepeatingBurst(frames, object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                if (running && gen == generation) result[CaptureResult.SENSOR_TIMESTAMP]?.let { cameraRate.add(it / 1000) }
                if (announced || gen != generation) return
                announced = true
                val c = rig.chars
                val range = c[CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE] ?: Range(0, 0)
                val ready = Ready(
                    plan = plan,
                    liveUltrawide = wideView != WideView.OFF,
                    mainFraction = rig.mainFraction,
                    hasFlash = c[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true,
                    exposureRange = range.lower..range.upper,
                    exposureStep = c[CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP]?.toFloat() ?: 0f,
                )
                notify { onReady(ready) }
            }
        }, handler)
    }

    // ---------------------------------------------------------------- live controls

    fun setZoom(ratio: Float) = handler.post {
        zoom = ratio
        renderer?.zoom = ratio
    }

    fun setExposure(index: Int) = handler.post {
        exposure = index
        runCatching { updateRequest() }
    }

    fun setTorch(on: Boolean) = handler.post {
        torch = on
        runCatching { updateRequest() }
    }

    /** While the ultrawide is off for a take, shows the main camera here instead. */
    fun setMainView(surface: Surface?, size: Size) = handler.post {
        renderer?.setView(surface, size, rig.chars[CameraCharacteristics.SENSOR_ORIENTATION] ?: 90)
    }

    // ---------------------------------------------------------------- recording

    /** @param rotation how the phone is held, as a Surface.ROTATION_* value. */
    fun startRecording(name: String, rotation: Int, audio: Boolean) {
        handler.post { beginTake(name, rotation, audio) }
    }

    private fun beginTake(name: String, rotation: Int, audio: Boolean) {
        if (recording || closing || failed) return
        val rec = recorder
        if (rec == null || session == null || probing) {
            queuedStart = { beginTake(name, rotation, audio) }
            return
        }
        recording = true
        stopping = false
        cameraRate = RateMeter()
        val plan = rig.plans[planIndex]
        val sensor = rig.chars[CameraCharacteristics.SENSOR_ORIENTATION] ?: 90
        notify { onRecording(0, 0f, 0) }
        rec.start(
            name, orientationHint = (sensor - rotation * 90 + 360) % 360, withAudio = audio,
            onProgress = { d, a, b -> notify { onRecording(d, a, b) } },
            onFinished = { result -> handler.post { finishTake(result, plan) } },
        )
        renderer?.encoding = true
        runCatching { updateRequest() }.onFailure {
            Log.e(TAG, "Couldn't start the LARP take", it)
            rec.stop()
        }
    }

    fun stopRecording() = handler.post { endTake() }

    private fun endTake() {
        if (!recording || stopping) return
        stopping = true
        // Take the encoders off the camera first, then let the last frames through before closing them.
        runCatching { if (closing) session?.stopRepeating() else updateRequest() }
        val rec = recorder
        handler.postDelayed({ renderer?.finish { rec?.stop() } ?: rec?.stop() }, 120)
    }

    private fun finishTake(result: TakeResult, plan: LarpPlan) {
        recording = false
        stopping = false
        val cameraFps = cameraRate.fps()
        Log.i(TAG, "LARP take: camera $cameraFps fps, file ${result.fps}, plan $plan, ultrawide view $wideView")
        notify { onRecorded(result, plan, cameraFps) }
        if (plan.fps > 30 && cameraRate.settled && cameraFps < plan.fps * 0.9f) {
            // The check was too optimistic, so ask less of the ultrawide next time.
            val next = WideView.entries.getOrNull(wideView.ordinal + 1)
            if (next != null) proven[plan] = next else tooFast += plan
        }
        // Encoders are good for one take, so the session needs new ones.
        if (!closing && !failed) return rebuild()
        session?.close()
        session = null
        releaseOutputs()
        if (closing) shutDown()
    }

    private fun releaseOutputs() {
        renderer?.release()
        recorder?.release()
        renderer = null
        recorder = null
    }

    // ---------------------------------------------------------------- closing

    /** Finishes any take in progress, then closes the camera. [then] runs on the main thread. */
    fun close(then: () -> Unit) = handler.post {
        onClosed = then
        if (closing) return@post
        closing = true
        if (recording) endTake() else shutDown()
        // Never leave the normal camera waiting on a phone that doesn't report back.
        handler.postDelayed({ reportClosed() }, 6000)
    }

    private fun shutDown() {
        generation++
        val camera = device
        session = null
        device = null
        closingDevice = camera
        camera?.close()
        releaseOutputs()
        // If the camera is still opening, onOpened comes back here to close it.
        if (camera == null && !opening) reportClosed()
    }

    private fun reportClosed() {
        val done = onClosed ?: return
        onClosed = null
        mainExecutor.execute(done)
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
    }

    private companion object {
        /** What earlier sessions learned about this phone, kept until the app is closed. */
        val proven = ConcurrentHashMap<LarpPlan, WideView>()
        val tooFast: MutableSet<LarpPlan> = ConcurrentHashMap.newKeySet()
    }
}
