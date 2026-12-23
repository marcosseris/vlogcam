package com.vlogcam.app.camera

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.math.abs

private const val TAG = "VlogCam"

/** Start a new file before 4 GB, which MP4 players and file systems can choke on. */
private const val MAX_FILE_BYTES = 3_800_000_000L
private const val SAMPLE_RATE = 48_000

internal data class FeedSpec(val size: Size, val fps: Int, val bitrate: Int)

/** Average frame rate, leaving out the first second while the cameras settle. */
internal class RateMeter {
    private var start = -1L
    private var from = -1L
    private var last = -1L
    private var frames = 0
    private var early = 0

    fun add(timeUs: Long) {
        if (start < 0) start = timeUs
        last = timeUs
        if (timeUs - start < 1_000_000) {
            early++
        } else {
            if (from < 0) from = timeUs
            frames++
        }
    }

    /** True once there's enough past the first second to judge by. */
    val settled get() = frames >= 10

    /** Falls back to the whole take when it's too short to skip anything. */
    fun fps(): Float = when {
        frames >= 10 && last > from -> (frames - 1) * 1_000_000f / (last - from)
        early + frames >= 2 && last > start -> (early + frames - 1) * 1_000_000f / (last - start)
        else -> 0f
    }
}

internal data class DualResult(
    val mainUri: Uri?,
    /** Frame rates that actually reached each file. */
    val mainFps: Float,
    val ultrawideFps: Float,
    val error: String?,
)

/**
 * Encodes two camera feeds to two HEVC files at once. Both files carry the same soundtrack and
 * share a clock, so they line up in an editor. Good for one take: make a new one afterwards.
 *
 * Everything except the audio loop and file closing runs on one media thread.
 */
internal class DualRecorder(private val context: Context, mainSpec: FeedSpec, ultrawideSpec: FeedSpec) {

    private val thread = HandlerThread("larp-media", Process.THREAD_PRIORITY_VIDEO).apply { start() }
    private val handler = Handler(thread.looper)
    private val io = Executors.newSingleThreadExecutor()

    private val main: Feed
    private val ultrawide: Feed
    private val feeds: List<Feed>

    val mainSurface: Surface get() = main.surface
    val ultrawideSurface: Surface get() = ultrawide.surface

    private enum class Phase { IDLE, WAITING, WRITING, STOPPING, DONE }

    private var phase = Phase.IDLE
    private var muxing = false
    private var baseName = ""
    private var orientation = 0
    private var error: String? = null
    private var onProgress: (Long, Float, Long) -> Unit = { _, _, _ -> }
    private var onFinished: (DualResult) -> Unit = {}

    private var audio: AudioLoop? = null
    private var audioFormat: MediaFormat? = null
    private val pendingAudio = ArrayDeque<Sample>()

    init {
        var first: Feed? = null
        try {
            first = Feed(mainSpec, "MAIN")
            ultrawide = Feed(ultrawideSpec, "ULTRAWIDE")
            main = first
        } catch (e: Exception) {
            first?.release()
            thread.quitSafely()
            io.shutdown()
            throw e
        }
        feeds = listOf(main, ultrawide)
    }

    // ---------------------------------------------------------------- control

    fun start(
        name: String,
        orientationHint: Int,
        withAudio: Boolean,
        onProgress: (durationNanos: Long, audioLevel: Float, bytes: Long) -> Unit,
        onFinished: (DualResult) -> Unit,
    ) = handler.post {
        if (phase != Phase.IDLE) return@post
        baseName = name
        orientation = orientationHint
        this.onProgress = onProgress
        this.onFinished = onFinished
        phase = Phase.WAITING
        if (withAudio) {
            audio = runCatching { AudioLoop().also { it.start() } }
                .onFailure { Log.w(TAG, "Recording without sound", it) }
                .getOrNull()
        }
        handler.postDelayed({
            if (phase == Phase.WAITING) {
                val silent = feeds.firstOrNull { it.firstPts < 0 }
                fail(if (silent != null) "no video arrived from the ${silent.name.lowercase()} camera" else "the encoder didn't start")
            }
        }, 4000)
        handler.post(progressTick)
    }

    fun stop() {
        handler.post { beginStop() }
    }

    private fun beginStop() {
        if (phase != Phase.WAITING && phase != Phase.WRITING) return
        phase = Phase.STOPPING
        audio?.stop()
        feeds.forEach { f -> runCatching { f.codec.signalEndOfInputStream() }.onFailure { f.ended = true } }
        handler.postDelayed({ finalizeFiles() }, 2500)
        checkEnded()
    }

    private fun checkEnded() {
        if (phase == Phase.STOPPING && feeds.all { it.ended } && audio?.running != true) finalizeFiles()
    }

    private fun fail(message: String) {
        if (phase == Phase.DONE || phase == Phase.IDLE) return
        Log.e(TAG, "Dual recording failed: $message")
        if (error == null) error = message
        audio?.stop()
        finalizeFiles()
    }

    /** Closes whatever was captured, even after an error, so a take is never thrown away needlessly. */
    private fun finalizeFiles() {
        if (phase == Phase.DONE) return
        if (!muxing) {
            runCatching { startWriting() }.onFailure { if (error == null) error = it.message }
        }
        phase = Phase.DONE
        handler.removeCallbacksAndMessages(null)
        feeds.forEach { it.closeAll() }
        io.execute {
            // Runs after the closes above have been processed.
            onFinished(
                DualResult(
                    mainUri = main.savedUri ?: ultrawide.savedUri,
                    mainFps = main.measuredFps(),
                    ultrawideFps = ultrawide.measuredFps(),
                    error = error ?: "nothing was recorded".takeIf { feeds.all { it.savedUri == null } },
                ),
            )
        }
    }

    /** Call once the camera no longer writes to the surfaces. */
    fun release() {
        handler.post {
            phase = Phase.DONE
            audio?.stop()
            feeds.forEach { it.release() }
            io.shutdown()
            thread.quitSafely()
        }
    }

    private val progressTick = object : Runnable {
        override fun run() {
            if (phase != Phase.WAITING && phase != Phase.WRITING) return
            val length = if (main.firstPts < 0) 0 else main.lastPts - main.firstPts
            onProgress(length * 1000, audio?.level ?: 0f, feeds.sumOf { it.bytes })
            handler.postDelayed(this, 200)
        }
    }

    // ---------------------------------------------------------------- writing

    private class Sample(val data: ByteBuffer, val info: MediaCodec.BufferInfo)

    private fun copy(buffer: ByteBuffer, info: MediaCodec.BufferInfo): Sample {
        val data = ByteBuffer.allocateDirect(info.size)
        buffer.position(info.offset).limit(info.offset + info.size)
        data.put(buffer).flip()
        return Sample(data, MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) })
    }

    private fun maybeStartWriting() {
        if (muxing || phase == Phase.DONE) return
        val videoReady = feeds.all { it.format != null && it.firstPts >= 0 }
        if (videoReady && (audio == null || audioFormat != null)) {
            startWriting()
            if (phase == Phase.WAITING) phase = Phase.WRITING
        }
    }

    private fun startWriting() {
        val live = feeds.filter { it.format != null && it.firstPts >= 0 }
        if (live.isEmpty()) return
        muxing = true
        val base = live.minOf { it.firstPts }
        live.forEach { it.current = Segment(it, base) }
        live.forEach { f ->
            f.pending.forEach { f.writeVideo(it.data, it.info) }
            f.pending.clear()
        }
        pendingAudio.forEach(::writeAudio)
        pendingAudio.clear()
    }

    private fun onAudio(sample: Sample) {
        if (phase == Phase.DONE) return
        if (!muxing) pendingAudio += sample
        else guarded { writeAudio(sample) }
    }

    private fun writeAudio(sample: Sample) = feeds.forEach { it.writeAudio(sample) }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.e(TAG, "Write failed", e)
            fail("couldn't write to storage – is it full?")
        }
    }

    /** One output file. Long takes roll over into several. */
    private inner class Segment(feed: Feed, val base: Long) {
        private val uri: Uri
        private val fd: ParcelFileDescriptor
        private val muxer: MediaMuxer
        private val videoTrack: Int
        private val audioTrack: Int
        var bytes = 0L
            private set
        private var hasVideo = false

        init {
            val part = ++feed.parts
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "${baseName}_${feed.name}" + if (part > 1) "_$part" else "")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, ALBUM)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)) { "couldn't create a video file" }
            fd = checkNotNull(resolver.openFileDescriptor(uri, "rw")) { "couldn't open the video file" }
            muxer = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer.setOrientationHint(orientation)
            videoTrack = muxer.addTrack(feed.format!!)
            audioTrack = audioFormat?.let(muxer::addTrack) ?: -1
            muxer.start()
        }

        fun write(video: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) {
            val track = if (video) videoTrack else audioTrack
            if (track < 0) return
            val out = MediaCodec.BufferInfo().apply {
                set(info.offset, info.size, info.presentationTimeUs - base, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
            }
            muxer.writeSampleData(track, data.duplicate(), out)
            bytes += info.size
            if (video) hasVideo = true
        }

        /** Runs on the IO thread: finishing a big file takes a moment. Returns the file if it's playable. */
        fun close(): Uri? {
            val ok = runCatching { muxer.stop() }.onFailure { Log.e(TAG, "Couldn't finish file", it) }.isSuccess && hasVideo
            runCatching { muxer.release() }
            runCatching { fd.close() }
            val resolver = context.contentResolver
            return if (ok) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                uri
            } else {
                resolver.delete(uri, null, null)
                null
            }
        }
    }

    // ---------------------------------------------------------------- video

    private inner class Feed(private val spec: FeedSpec, val name: String) {
        val codec: MediaCodec
        val surface: Surface
        var format: MediaFormat? = null
        val pending = ArrayDeque<Sample>()
        var current: Segment? = null
        private var previous: Segment? = null
        var parts = 0
        @Volatile var savedUri: Uri? = null
        var ended = false
        var firstPts = -1L
        var lastPts = -1L
        var bytes = 0L
        private val rate = RateMeter()
        private var clockOffset = 0L

        init {
            val mime = MediaFormat.MIMETYPE_VIDEO_HEVC
            val fmt = MediaFormat.createVideoFormat(mime, spec.size.width, spec.size.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_FRAME_RATE, spec.fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                // Without this the encoder may clock itself for less than two live 4K feeds need.
                setInteger(MediaFormat.KEY_OPERATING_RATE, spec.fps)
            }
            val encoder = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && !it.isAlias && mime in it.supportedTypes }
                .sortedByDescending { it.isHardwareAccelerated }
                .firstOrNull { it.getCapabilitiesForType(mime).videoCapabilities?.isSizeSupported(spec.size.width, spec.size.height) == true }
                ?: throw IllegalStateException("No ${spec.size} HEVC encoder")
            val bitrates = encoder.getCapabilitiesForType(mime).videoCapabilities.bitrateRange
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrates.clamp(spec.bitrate))

            codec = MediaCodec.createByCodecName(encoder.name)
            try {
                codec.setCallback(callback(), handler)
                codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                surface = codec.createInputSurface()
                codec.start()
            } catch (e: Exception) {
                codec.release()
                throw e
            }
        }

        private fun callback() = object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                this@Feed.format = format
                guarded { maybeStartWriting() }
            }

            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                try {
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!isConfig && info.size > 0 && phase != Phase.IDLE && phase != Phase.DONE) {
                        codec.getOutputBuffer(index)?.let { guarded { onVideo(it, info) } }
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
                    codec.releaseOutputBuffer(index, false)
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "$name encoder already stopped", e)
                }
                checkEnded()
            }

            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) =
                fail("the ${name.lowercase()} encoder stopped (${e.diagnosticInfo})")
        }

        private fun onVideo(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            if (firstPts < 0) {
                // Cameras stamp frames with either of two clocks. Put everything on System.nanoTime(), like the audio.
                val monotonic = System.nanoTime() / 1000
                val boot = SystemClock.elapsedRealtimeNanos() / 1000
                val pts = info.presentationTimeUs
                clockOffset = if (abs(pts - boot) < abs(pts - monotonic)) monotonic - boot else 0
            }
            info.presentationTimeUs += clockOffset
            if (firstPts < 0) firstPts = info.presentationTimeUs
            lastPts = info.presentationTimeUs
            rate.add(info.presentationTimeUs)
            bytes += info.size
            if (muxing) {
                writeVideo(buffer, info)
            } else {
                pending += copy(buffer, info)
                maybeStartWriting()
            }
        }

        fun writeVideo(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
            var seg = current ?: return
            val isKey = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            if (isKey && seg.bytes > MAX_FILE_BYTES) {
                previous?.let(::finish)
                previous = seg
                seg = Segment(this, info.presentationTimeUs)
                current = seg
                if (audio == null) {
                    previous?.let(::finish)
                    previous = null
                }
            }
            seg.write(true, buffer, info)
        }

        fun writeAudio(sample: Sample) {
            val seg = current ?: return
            if (sample.info.presentationTimeUs < seg.base) {
                // Sound lags picture slightly, so the tail belongs to the file we just rolled over from.
                previous?.write(false, sample.data, sample.info)
            } else {
                previous?.let(::finish)
                previous = null
                seg.write(false, sample.data, sample.info)
            }
        }

        private fun finish(segment: Segment) = io.execute { segment.close()?.let { savedUri = it } }

        fun closeAll() {
            previous?.let(::finish)
            current?.let(::finish)
            previous = null
            current = null
        }

        fun measuredFps(): Float = rate.fps()

        fun release() {
            runCatching { codec.stop() }
            codec.release()
            surface.release()
        }
    }

    // ---------------------------------------------------------------- audio

    private inner class AudioLoop {
        @Volatile var level = 0f
        @Volatile var running = true
            private set
        @Volatile private var stopping = false

        private val record: AudioRecord
        private val channels: Int
        private val codec: MediaCodec

        init {
            val opened = open(2) ?: open(1) ?: throw IllegalStateException("Microphone unavailable")
            record = opened
            channels = opened.channelCount
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000 * channels)
            }
            val c = try {
                MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            } catch (e: Exception) {
                record.release()
                throw e
            }
            try {
                c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                c.start()
                record.startRecording()
            } catch (e: Exception) {
                c.release()
                record.release()
                throw e
            }
            codec = c
        }

        // The caller only asks for sound once RECORD_AUDIO is granted.
        @SuppressLint("MissingPermission")
        private fun open(channelCount: Int): AudioRecord? = runCatching {
            val mask = if (channelCount == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
            val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, mask, AudioFormat.ENCODING_PCM_16BIT)
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(mask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
                )
                .setBufferSizeInBytes(maxOf(min * 4, SAMPLE_RATE / 2 * channelCount))
                .build()
                .takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        }.getOrNull()

        fun start() = Thread(::run, "larp-audio").start()

        fun stop() {
            stopping = true
        }

        private fun run() {
            try {
                encode()
            } catch (e: Exception) {
                Log.e(TAG, "Sound recording stopped", e)
            } finally {
                runCatching { record.stop() }
                record.release()
                runCatching { codec.stop() }
                codec.release()
                running = false
                handler.post { checkEnded() }
            }
        }

        private fun encode() {
            val frameBytes = 2 * channels
            val pcm = ShortArray(1024 * channels)
            val info = MediaCodec.BufferInfo()
            val stamp = AudioTimestamp()
            var framesRead = 0L
            var lastPts = 0L
            var endSent = false
            while (true) {
                if (!endSent) {
                    val read = record.read(pcm, 0, pcm.size)
                    check(read >= 0) { "AudioRecord error $read" }
                    var peak = 0
                    for (i in 0 until read) peak = maxOf(peak, abs(pcm[i].toInt()))
                    level = peak / 32768f

                    val captured = if (record.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                        stamp.nanoTime + (framesRead - stamp.framePosition) * 1_000_000_000L / SAMPLE_RATE
                    } else {
                        System.nanoTime() - read / channels * 1_000_000_000L / SAMPLE_RATE
                    }
                    framesRead += read / channels
                    lastPts = maxOf(lastPts + 1, captured / 1000)

                    val index = codec.dequeueInputBuffer(20_000)
                    if (index >= 0) {
                        codec.getInputBuffer(index)!!.asShortBuffer().put(pcm, 0, read)
                        endSent = stopping
                        codec.queueInputBuffer(
                            index, 0, read / channels * frameBytes, lastPts,
                            if (endSent) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
                        )
                    }
                }
                while (true) {
                    val index = codec.dequeueOutputBuffer(info, if (endSent) 10_000 else 0)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val fmt = codec.outputFormat
                        handler.post { audioFormat = fmt; guarded { maybeStartWriting() } }
                    } else if (index >= 0) {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val sample = copy(codec.getOutputBuffer(index)!!, info)
                            handler.post { onAudio(sample) }
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    } else break
                }
            }
        }
    }
}
