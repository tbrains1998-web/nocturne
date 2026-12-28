package com.nocturne.rec

import android.annotation.SuppressLint
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Screen + sound recorder: screen -> H.264, phone sound and mic mixed -> AAC, both into one MP4.
 *
 * Every encoded sample waits [HOLD_US] before it is written, so parts that must not be seen (the pull-down
 * menu, paused stretches) can still be cut out after the fact. See [CutGate].
 */
class Recorder(
    private val projection: MediaProjection,
    private val screenW: Int,
    private val screenH: Int,
    private val dpi: Int,
    wantPhoneSound: Boolean,
    wantMic: Boolean,
    private val quality: VideoQuality,
    out: FileDescriptor,
    /** Ask for many key frames in the first seconds, so [StartCutter] can cut there. */
    keysAtStart: Boolean,
) {
    companion object {
        const val TAG = "Nocturne"
        const val HOLD_US = 2_000_000L
        private const val RATE = 48_000
        private const val CHUNK = 960 // 20 ms of audio frames
        private const val VIDEO = 0
        private const val AUDIO = 1

        /** Roughest picture the encoder may make (QP). Without a limit, fast motion on step Medium was blocky and also bigger. */
        private const val MAX_QP = 42

        fun nowUs() = System.nanoTime() / 1000

        /** Limits of the encoder that [start] uses. Asked once per app run, so the slider never opens an encoder mid-recording. */
        val encoderLimits: EncoderLimits by lazy {
            val probe = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                val caps = probe.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
                if (caps == null) EncoderLimits(isSizeSupported = { _, _ -> false })
                else EncoderLimits(caps.widthAlignment, caps.heightAlignment, { caps.bitrateRange.clamp(it) }, caps::isSizeSupported)
            } finally {
                probe.release()
            }
        }
    }

    private class Sample(val track: Int, val data: ByteBuffer, val pts: Long, val flags: Int)

    private val lock = Any()
    private val gate = CutGate()
    private val startKeys = if (keysAtStart) StartKeys() else null

    /** End of the last cut that has an end. Until then pictures are hidden. */
    private var shownFrom = 0L
    private val pending = ArrayDeque<Sample>()
    private val muxer = MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxerStarted = false

    /** The file takes no more, for example because the phone is full. What was written before can still be finished with [stop]. */
    @Volatile var writeFailed = false
        private set
    private var needKeyFrame = false
    private var written = 0
    private var writtenVideo = 0
    private var loggedClock = false

    private val videoThread = HandlerThread("nocturne-video").apply { start() }
    private val videoHandler = Handler(videoThread.looper)
    private val videoDone = CountDownLatch(1)
    private lateinit var videoCodec: MediaCodec
    private lateinit var inputSurface: Surface
    private var virtualDisplay: VirtualDisplay? = null

    private val phoneRec: AudioRecord? = if (wantPhoneSound) makePhoneRecord() else null
    private val micRec: AudioRecord? = if (wantMic) makeMicRecord(echoCancel = phoneRec != null) else null
    private val audioOn = phoneRec != null || micRec != null
    private var audioCodec: MediaCodec? = null
    private var audioThread: Thread? = null
    @Volatile private var running = false

    val hasPhoneSound get() = phoneRec != null
    val hasMic get() = micRec != null

    /** The first [skipUs] are not kept, see [RecordRules.startSkipUs]. */
    fun start(skipUs: Long) {
        val (w, h, bitrate) = quality.plan(screenW, screenH, encoderLimits)
        Log.i(TAG, "video ${w}x$h @ $bitrate bps ($quality), phone sound=${phoneRec != null}, mic=${micRec != null}")

        videoCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        // Android does not say what an encoder without this feature does with the QP keys, so it does not get them.
        val limitQp = Build.VERSION.SDK_INT >= 31 && videoCodec.codecInfo
            .getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).isFeatureSupported(CodecCapabilities.FEATURE_QpBounds)
        Log.i(TAG, "encoder ${videoCodec.name}, QP limit ${if (limitQp) MAX_QP else "not supported"}")
        val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 60)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // A still screen produces no new frames; repeat the last one, so there is also a picture after a cut.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, RecordRules.REPEAT_US)
            if (limitQp) {
                // The general key alone still let the frames between key frames get rougher than this.
                setInteger(MediaFormat.KEY_VIDEO_QP_MAX, MAX_QP)
                setInteger(MediaFormat.KEY_VIDEO_QP_I_MAX, MAX_QP)
                setInteger(MediaFormat.KEY_VIDEO_QP_P_MAX, MAX_QP)
            }
        }
        videoCodec.setCallback(videoCallback, videoHandler)
        videoCodec.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = videoCodec.createInputSurface()
        videoCodec.start()

        if (audioOn) {
            val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, VideoQuality.AUDIO_BPS)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK * 2 * 2 * 4)
            }
            audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
        }

        val showFrom = nowUs() + skipUs
        synchronized(lock) {
            gate.cut(0, showFrom)
            shownFrom = showFrom
        }
        Log.i(TAG, "show from $showFrom (start)")
        videoHandler.postDelayed({ requestKeyFrame() }, skipUs / 1000 + 5)
        running = true
        virtualDisplay = projection.createVirtualDisplay(
            "Nocturne", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, inputSurface, null, null,
        )
        audioCodec?.let { enc -> audioThread = Thread({ audioLoop(enc) }, "nocturne-audio").apply { start() } }
    }

    /**
     * Hide (or show again) what is being recorded. [rewindUs] reaches back in time when hiding starts;
     * [tailUs] keeps hiding a little longer after showing again (menus slide away).
     */
    fun setHidden(hidden: Boolean, rewindUs: Long, tailUs: Long) {
        synchronized(lock) {
            val now = nowUs()
            if (hidden) {
                if (!gate.isOpen) startKeys?.cutBack(rewindUs)
                gate.open(now - rewindUs)
                Log.i(TAG, "hide from ${now - rewindUs} (now $now)")
            } else if (gate.isOpen) {
                gate.close(now + tailUs)
                shownFrom = maxOf(shownFrom, now + tailUs)
                Log.i(TAG, "show from ${now + tailUs} (now $now)")
                // The first frame after a cut must be a key frame; ask for one right when the cut ends.
                videoHandler.postDelayed({ requestKeyFrame() }, tailUs / 1000 + 5)
            }
        }
    }

    /**
     * Stops everything and finishes the file. Returns true if the file has any frames in it. After an error it is false, but
     * the file can still be complete. No other step here may keep the file from being finished.
     */
    fun stop(): Boolean {
        running = false
        // Stopping the inputs wakes a read that is blocked waiting for sound.
        runCatching { phoneRec?.stop() }
        runCatching { micRec?.stop() }
        audioThread?.join(3_000)
        val started = ::videoCodec.isInitialized
        if (started) {
            runCatching { videoCodec.signalEndOfInputStream() }
            if (!videoDone.await(3, TimeUnit.SECONDS)) Log.w(TAG, "video encoder did not finish in time")
        }
        runCatching { virtualDisplay?.release() }.onFailure { Log.e(TAG, "virtual display", it) }
        val ok = synchronized(lock) {
            runCatching { drain(all = true) }.onFailure { Log.e(TAG, "last samples not written", it) }
            Log.i(TAG, "stopped, $writtenVideo video + ${written - writtenVideo} audio samples written")
            muxerStarted && writtenVideo > 0 &&
                runCatching { muxer.stop() }.onFailure { Log.e(TAG, "muxer stop failed", it) }.isSuccess
        }
        runCatching { muxer.release() }
        if (started) {
            runCatching { videoCodec.stop() }
            runCatching { videoCodec.release() }
        }
        audioCodec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        runCatching { phoneRec?.release() }
        runCatching { micRec?.release() }
        if (::inputSurface.isInitialized) runCatching { inputSurface.release() }
        videoThread.quitSafely()
        return ok
    }

    // ---- video ----

    private val videoCallback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                if (!loggedClock) {
                    loggedClock = true
                    Log.i(TAG, "clock check: first video pts=${info.presentationTimeUs} now=${nowUs()}")
                }
                val buf = codec.getOutputBuffer(index)!!
                add(Sample(VIDEO, copy(buf, info), info.presentationTimeUs, info.flags))
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                val pts = info.presentationTimeUs
                val (missing, extra) = synchronized(lock) {
                    gate.askForKey(pts, key, nowUs()) to (startKeys?.ask(pts, gate.isOpen || pts < shownFrom) == true)
                }
                if (missing) {
                    Log.i(TAG, "still no key frame after the cut: got $pts key=$key")
                    requestKeyFrame()
                } else if (extra) {
                    requestKeyFrame(log = false) // about 125 times per recording
                }
            }
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) videoDone.countDown()
        }

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            synchronized(lock) {
                videoFormat = format
                startMuxerIfReady()
            }
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
            Log.e(TAG, "video encoder error", e)
            videoDone.countDown()
        }
    }

    private fun requestKeyFrame(log: Boolean = true) {
        runCatching {
            videoCodec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        }.onSuccess { if (log) Log.i(TAG, "key frame asked for at ${nowUs()}") }.onFailure { Log.w(TAG, "asking for a key frame failed", it) }
    }

    // ---- audio ----

    @SuppressLint("MissingPermission") // checked before the recording starts
    private fun makePhoneRecord(): AudioRecord? = runCatching {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        AudioRecord.Builder()
            .setAudioFormat(pcm(AudioFormat.CHANNEL_IN_STEREO))
            .setBufferSizeInBytes(RATE * 2 * 2) // 1 s
            .setAudioPlaybackCaptureConfig(cfg)
            .build()
    }.onFailure { Log.e(TAG, "phone sound unavailable", it) }.getOrNull()?.takeIf { okOrRelease(it, "phone sound") }

    /** With phone sound on, the mic also hears the speaker; the voice-call source cancels that echo on most phones. */
    @SuppressLint("MissingPermission")
    private fun makeMicRecord(echoCancel: Boolean): AudioRecord? = runCatching {
        val source = if (echoCancel) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC
        AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(pcm(AudioFormat.CHANNEL_IN_MONO))
            .setBufferSizeInBytes(RATE * 2) // 1 s
            .build()
    }.onFailure { Log.e(TAG, "mic unavailable", it) }.getOrNull()?.takeIf { okOrRelease(it, "mic") }

    private fun pcm(mask: Int) = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(mask).build()

    private fun okOrRelease(r: AudioRecord, name: String): Boolean {
        if (r.state == AudioRecord.STATE_INITIALIZED) return true
        Log.e(TAG, "$name AudioRecord did not initialize")
        r.release()
        return false
    }

    /**
     * Mixes phone sound and mic into stereo chunks and encodes them. One source paces the loop with blocking
     * reads (the mic if on, since it always runs in real time); the other is read without blocking into a FIFO.
     */
    private fun audioLoop(enc: MediaCodec) {
        val pacer: AudioRecord = micRec ?: phoneRec!!
        val other: AudioRecord? = if (pacer === micRec) phoneRec else null
        val pacerStereo = pacer === phoneRec
        val pacerBuf = ShortArray(CHUNK * (if (pacerStereo) 2 else 1))
        val fifo = ShortFifo(RATE * 2) // 1 s of stereo phone sound
        val otherBuf = ShortArray(RATE / 5 * 2)
        val phoneChunk = ShortArray(CHUNK * 2)
        val mix = ShortArray(CHUNK * 2)
        val info = MediaCodec.BufferInfo()

        phoneRec?.startRecording()
        micRec?.startRecording()
        // One silent chunk first: the encoder reports its format only after its first input, and the file
        // cannot start until it knows that format, even if no sound comes for a while.
        val base = nowUs()
        var frames = 0L
        mix.fill(0)
        queue(enc, mix, base, 0, info)
        frames += CHUNK
        var waits = 0
        while (synchronized(lock) { audioFormat == null } && waits++ < 50 && running) drainAudio(enc, info, 10_000)
        var fifoPrimed = false
        val levels = LevelLog(if (pacerStereo) "phone" else "mic", if (pacerStereo) "-" else "phone")
        try {
            while (running) {
                val readStart = nowUs()
                if (!readFully(pacer, pacerBuf)) break
                // If the phone-sound-only input ever stalls (nothing playing), fill the whole gap with silence
                // so the sound that follows stays in step with the picture. Only a read that really blocked
                // (> 3 chunks) counts as a stall; a short delay of this thread is caught up from the buffer.
                if (other == null && pacerStereo && nowUs() - readStart > 3 * CHUNK * 1_000_000L / RATE) {
                    val behind = (nowUs() - base) * RATE / 1_000_000L - frames - 2 * CHUNK
                    var chunks = behind / CHUNK
                    if (chunks > 0) Log.w(TAG, "phone sound stalled, filling ${chunks * CHUNK * 1000 / RATE} ms of silence")
                    while (chunks-- > 0 && running) {
                        mix.fill(0)
                        queue(enc, mix, base + frames * 1_000_000L / RATE, 0, info)
                        frames += CHUNK
                    }
                }
                if (other != null) {
                    val n = other.read(otherBuf, 0, otherBuf.size, AudioRecord.READ_NON_BLOCKING)
                    if (n > 0) fifo.push(otherBuf, n)
                    if (!fifoPrimed) {
                        // Drop what piled up before the mic delivered its first chunk, or phone sound stays late.
                        fifo.clear()
                        fifoPrimed = true
                    }
                    // Keep phone sound close behind the mic. In tests the FIFO stayed between ~40 and ~60 ms;
                    // if the two inputs' clocks ever drift apart, drop a few single frames per chunk (inaudible)
                    // instead of cutting a block (an audible click). Far behind: jump.
                    val target = 4 * CHUNK * 2
                    if (fifo.size > 2 * target) fifo.trimTo(target)
                    else if (fifo.size > target) fifo.trimTo(fifo.size - 8) // 4 stereo frames per 20 ms
                }
                if (pacerStereo) {
                    pacerBuf.copyInto(mix)
                } else {
                    phoneChunk.fill(0)
                    if (phoneRec != null) fifo.pop(phoneChunk)
                    for (i in 0 until CHUNK) {
                        val m = pacerBuf[i].toInt()
                        mix[2 * i] = clamp(phoneChunk[2 * i] + m)
                        mix[2 * i + 1] = clamp(phoneChunk[2 * i + 1] + m)
                    }
                }
                levels.add(pacerBuf, if (pacerStereo) mix else phoneChunk, mix, fifo.size)
                queue(enc, mix, base + frames * 1_000_000L / RATE, 0, info)
                frames += CHUNK
            }
        } catch (e: Exception) {
            Log.e(TAG, "audio loop failed", e)
        }
        runCatching { phoneRec?.stop() }
        runCatching { micRec?.stop() }
        runCatching {
            mix.fill(0)
            queue(enc, mix, base + frames * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM, info)
            var tries = 0
            while (!drainAudio(enc, info, 10_000) && tries++ < 100) Unit
        }
    }

    private fun readFully(r: AudioRecord, buf: ShortArray): Boolean {
        var off = 0
        while (off < buf.size && running) {
            val n = r.read(buf, off, buf.size - off)
            if (n < 0) { Log.e(TAG, "AudioRecord.read error $n"); return false }
            off += n
        }
        return off == buf.size
    }

    private fun clamp(v: Int): Short = v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

    private fun queue(enc: MediaCodec, pcm: ShortArray, pts: Long, flags: Int, info: MediaCodec.BufferInfo) {
        val idx = enc.dequeueInputBuffer(20_000)
        if (idx < 0) {
            Log.w(TAG, "audio encoder busy, chunk dropped")
        } else {
            val b = enc.getInputBuffer(idx)!!
            b.clear()
            b.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm)
            enc.queueInputBuffer(idx, 0, pcm.size * 2, pts, flags)
        }
        drainAudio(enc, info, 0)
    }

    /** Takes finished AAC frames out of the encoder. Returns true once the end of the stream came out. */
    private fun drainAudio(enc: MediaCodec, info: MediaCodec.BufferInfo, timeoutUs: Long): Boolean {
        while (true) {
            val idx = enc.dequeueOutputBuffer(info, timeoutUs)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> synchronized(lock) {
                    audioFormat = enc.outputFormat
                    startMuxerIfReady()
                }
                idx >= 0 -> {
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        add(Sample(AUDIO, copy(enc.getOutputBuffer(idx)!!, info), info.presentationTimeUs, info.flags))
                    }
                    enc.releaseOutputBuffer(idx, false)
                    if (eos) return true
                }
                else -> return false
            }
        }
    }

    // ---- writing ----

    private fun copy(src: ByteBuffer, info: MediaCodec.BufferInfo): ByteBuffer {
        src.position(info.offset)
        src.limit(info.offset + info.size)
        val dst = ByteBuffer.allocateDirect(info.size)
        dst.put(src)
        dst.flip()
        return dst
    }

    private fun add(s: Sample) {
        synchronized(lock) {
            pending.addLast(s)
            drain(all = false)
        }
    }

    private fun startMuxerIfReady() {
        if (muxerStarted) return
        val vf = videoFormat ?: return
        if (audioOn && audioFormat == null) return
        videoTrack = muxer.addTrack(vf)
        audioFormat?.let { audioTrack = muxer.addTrack(it) }
        muxer.start()
        muxerStarted = true
        Log.i(TAG, "muxer started (audio track=${audioTrack >= 0})")
    }

    /** Writes samples that have waited long enough (or all of them). Caller holds [lock]. */
    private fun drain(all: Boolean) {
        if (writeFailed) pending.clear()
        if (!muxerStarted) return
        val readyBefore = nowUs() - HOLD_US
        val info = MediaCodec.BufferInfo()
        while (pending.isNotEmpty()) {
            val s = pending.first()
            if (!all && s.pts > readyBefore) break
            pending.removeFirst()
            val t = gate.map(s.pts)
            if (s.track == VIDEO) {
                if (t == null) { needKeyFrame = true; continue }
                if (needKeyFrame) {
                    if (s.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME == 0) continue
                    needKeyFrame = false
                    Log.i(TAG, "first frame after a cut: ${s.pts}") // compare with "show from"
                }
            }
            if (t == null) continue
            if (s.track == AUDIO && audioTrack < 0) continue
            info.set(0, s.data.remaining(), t, s.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
            try {
                muxer.writeSampleData(if (s.track == VIDEO) videoTrack else audioTrack, s.data, info)
            } catch (e: Exception) {
                Log.e(TAG, "the file takes no more", e) // not caught, this would end the app and lose the recording
                writeFailed = true
                pending.clear()
                return
            }
            written++
            if (s.track == VIDEO) writtenVideo++
        }
    }
}

/** Logs the loudest sample of each input about once a second, to see what the inputs really deliver. */
private class LevelLog(private val nameA: String, private val nameB: String) {
    private var peakA = 0
    private var peakB = 0
    private var peakMix = 0
    private var chunks = 0

    fun add(a: ShortArray, b: ShortArray, mix: ShortArray, fifo: Int) {
        peakA = maxOf(peakA, peak(a))
        peakB = maxOf(peakB, peak(b))
        peakMix = maxOf(peakMix, peak(mix))
        if (++chunks >= 50) {
            Log.d(Recorder.TAG, "levels: $nameA peak=$peakA $nameB peak=$peakB mix peak=$peakMix fifo=$fifo")
            peakA = 0; peakB = 0; peakMix = 0; chunks = 0
        }
    }

    private fun peak(s: ShortArray): Int {
        var p = 0
        for (v in s) { val x = kotlin.math.abs(v.toInt()); if (x > p) p = x }
        return p
    }
}

/** Small ring buffer of 16-bit samples. Overflow drops the oldest samples. */
class ShortFifo(capacity: Int) {
    private val buf = ShortArray(capacity)
    private var head = 0
    var size = 0
        private set

    fun push(src: ShortArray, n: Int) {
        for (i in 0 until n) {
            if (size == buf.size) { head = (head + 1) % buf.size; size-- }
            buf[(head + size) % buf.size] = src[i]
            size++
        }
    }

    fun clear() { head = 0; size = 0 }

    /** Drops the oldest samples until at most [max] remain. [max] should be a multiple of the channel count. */
    fun trimTo(max: Int) {
        if (size <= max) return
        val drop = size - max
        head = (head + drop) % buf.size
        size = max
    }

    /** Fills [dst] from the front; anything missing stays as it was (callers zero it first). */
    fun pop(dst: ShortArray): Int {
        val n = minOf(dst.size, size)
        for (i in 0 until n) dst[i] = buf[(head + i) % buf.size]
        head = (head + n) % buf.size
        size -= n
        return n
    }
}
