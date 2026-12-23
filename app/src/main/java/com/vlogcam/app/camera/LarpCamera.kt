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

/** What each camera records in LARP mode. */
internal data class LarpPlan(val main: VideoResolution, val mainFps: Int, val ultrawide: VideoResolution) {
    val ultrawideFps get() = 30
    val mainLabel get() = "${main.label}$mainFps"
    val ultrawideLabel get() = "${ultrawide.label}$ultrawideFps"

    companion object {
        /** What LARP is for, then what to settle for if the phone refuses it. */
        val LADDER = listOf(
            LarpPlan(VideoResolution.UHD, 60, VideoResolution.UHD),
            LarpPlan(VideoResolution.UHD, 30, VideoResolution.UHD),
            LarpPlan(VideoResolution.UHD, 60, VideoResolution.FHD),
            LarpPlan(VideoResolution.UHD, 30, VideoResolution.FHD),
            LarpPlan(VideoResolution.FHD, 30, VideoResolution.FHD),
        )
    }
}

/** Width of a lens's 16:9 picture at a distance of 1. The ratio of two of these is their relative framing. */
internal fun frameWidth(sensorWidth: Float, sensorHeight: Float, focalLength: Float): Float =
    minOf(sensorWidth, sensorHeight * 16f / 9f) / focalLength

/**
 * Runs the main and ultrawide lenses together. CameraX can't do this with two rear lenses, so this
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
        fun onRecorded(result: DualResult, plan: LarpPlan, cameraFps: Float)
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
    private var recorder: DualRecorder? = null
    private var renderer: CropRenderer? = null
    private var planIndex = 0
    private var recording = false
    private var cameraRate = RateMeter()

    /** Running both lenses briefly before the first take, to see whether they really reach the plan's rate. */
    private var probing = false
    /** Ask for the ultrawide on every other frame only. Right at 60 fps, wrong if the cameras fall to 30. */
    private var alternate = true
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
            Range(it.mainFps, it.mainFps) in rates &&
                supports(main.first, it.main, it.mainFps) && supports(ultrawide.first, it.ultrawide, it.ultrawideFps)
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
                val rec = DualRecorder(
                    context,
                    FeedSpec(plan.main.toSize(), plan.mainFps, maxBitrate(plan.main, plan.mainFps)),
                    FeedSpec(plan.ultrawide.toSize(), plan.ultrawideFps, maxBitrate(plan.ultrawide, plan.ultrawideFps)),
                )
                recorder = rec
                val crop = CropRenderer(plan.main.toSize(), rec.mainSurface).also { it.zoom = zoom }
                renderer = crop
                val outputs = listOf(
                    OutputConfiguration(previewSurface).apply { setPhysicalCameraId(rig.ultrawide) },
                    OutputConfiguration(rec.ultrawideSurface).apply { setPhysicalCameraId(rig.ultrawide) },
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
        fail("This phone can't record from the main and ultrawide cameras at the same time")
    }

    private fun sessionCallback(gen: Int, plan: LarpPlan) = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(s: CameraCaptureSession) {
            if (gen != generation || closing) return
            session = s
            try {
                if (plan.mainFps > 30 && plan !in proven) return probe(gen, plan)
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

    /** Phones can accept 60 fps from two lenses and then quietly run at 30. Better to find out before a take. */
    private fun probe(gen: Int, plan: LarpPlan) {
        probing = true
        cameraRate = RateMeter()
        updateRequest()
        handler.postDelayed({
            if (gen != generation || closing || !probing) return@postDelayed
            probing = false
            val fps = cameraRate.fps()
            Log.i(TAG, "LARP probe of $plan ran at $fps fps")
            if (fps >= plan.mainFps * 0.9f) {
                proven += plan
                runCatching { updateRequest(announce = true) }.onFailure { fail("Couldn't start LARP: ${it.message}") }
                queuedStart?.also { queuedStart = null }?.invoke()
            } else {
                // The ultrawide was only feeding the small viewfinder, so a lower ultrawide resolution won't help.
                tooFast += LarpPlan.LADDER.filter { it.mainFps >= plan.mainFps }
                rebuild()
            }
        }, 2500)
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
            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(plan.mainFps, plan.mainFps))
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
        fun frame(withUltrawide: Boolean) = request(camera, plan).apply {
            addTarget(previewSurface)
            if (takingFrames || probing) renderer?.let { addTarget(it.input) }
            if (takingFrames && withUltrawide) {
                recorder?.let { addTarget(it.ultrawideSurface) }
            }
        }.build()
        // Both lenses share one capture rate, so at 60 only every other frame asks for the 4K ultrawide picture.
        // That gives a 30 fps file without the phone processing 4K frames nobody wants. The small preview
        // stays in every frame so that lens never stops.
        val frames = if (takingFrames && alternate && plan.mainFps == plan.ultrawideFps * 2) listOf(frame(true), frame(false)) else listOf(frame(true))
        var announced = !announce
        s.setRepeatingBurst(frames, object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                if ((takingFrames || probing) && gen == generation) result[CaptureResult.SENSOR_TIMESTAMP]?.let { cameraRate.add(it / 1000) }
                if (announced || gen != generation) return
                announced = true
                val c = rig.chars
                val range = c[CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE] ?: Range(0, 0)
                val ready = Ready(
                    plan = plan,
                    mainFraction = rig.mainFraction,
                    hasFlash = c[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true,
                    exposureRange = range.lower..range.upper,
                    exposureStep = c[CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP]?.toFloat() ?: 0f,
                )
                notify { onReady(ready) }
            }
        }, handler)
    }

    private fun VideoResolution.toSize() = Size(width, height)

    private fun maxBitrate(res: VideoResolution, fps: Int) = targetBitrate(res, Bitrate.MAX, fps)!!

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
        alternate = true
        cameraRate = RateMeter()
        val rate = cameraRate
        val plan = rig.plans[planIndex]
        val sensor = rig.chars[CameraCharacteristics.SENSOR_ORIENTATION] ?: 90
        notify { onRecording(0, 0f, 0) }
        rec.start(
            name, orientationHint = (sensor - rotation * 90 + 360) % 360, withAudio = audio,
            onProgress = { d, a, b -> notify { onRecording(d, a, b) } },
            onFinished = { result -> handler.post { finishTake(result, plan) } },
        )
        if (plan.mainFps > 30) {
            // If the cameras slow to 30 after all, skipping frames would leave the ultrawide with only 15.
            handler.postDelayed({
                if (rate === cameraRate && recording && !stopping && rate.fps() < 45f) {
                    alternate = false
                    runCatching { updateRequest() }
                }
            }, 2000)
        }
        renderer?.encoding = true
        runCatching { updateRequest() }.onFailure {
            Log.e(TAG, "Couldn't start LARP feeds", it)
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

    private fun finishTake(result: DualResult, plan: LarpPlan) {
        recording = false
        stopping = false
        val cameraFps = cameraRate.fps()
        Log.i(TAG, "LARP take: camera $cameraFps fps, main ${result.mainFps}, ultrawide ${result.ultrawideFps}, plan $plan")
        notify { onRecorded(result, plan, cameraFps) }
        if (plan.mainFps > 30 && cameraRate.settled && cameraFps < plan.mainFps * 0.9f) tooFast += plan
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
        val proven: MutableSet<LarpPlan> = ConcurrentHashMap.newKeySet()
        val tooFast: MutableSet<LarpPlan> = ConcurrentHashMap.newKeySet()
    }
}
