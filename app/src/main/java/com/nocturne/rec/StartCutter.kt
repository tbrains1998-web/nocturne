package com.nocturne.rec

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.util.Log
import java.io.FileDescriptor
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Cuts off the part of a finished recording before TikTok's progress line is dragged to the left ([StartLine]).
 * Nothing is encoded again, and the full video is only read. All of it is slow: never call it on the main thread.
 */
object StartCutter {
    /** The search gives up after this long. */
    private const val FIND_US = 20_000_000L

    /** The clip starts again about 190 ms after the jump, so a key frame later than this could cost some of it. */
    private const val LATEST_US = 150_000L

    /** An MP4 file rounds its times, so they may differ this much. */
    private const val ROUNDING_US = 2_000L

    /** One picture or piece of sound. [data] is only valid until the next one is read. */
    class Sample(val track: Int, val timeUs: Long, val key: Boolean, val data: ByteBuffer)

    /** Time of the key frame to cut at. Null: no clear jump, or anything went wrong, so cut nothing. */
    fun find(ctx: Context, video: Uri): Long? {
        val began = Recorder.nowUs()
        var jump: Long? = null
        val key = runCatching {
            open(ctx, video) { ex ->
                val keys = ArrayList<Long>()
                jump = jumpUs(ex, keys, began + FIND_US)
                jump?.let {
                    // The decoder may not have been given the pictures right after the jump yet.
                    while (ex.sampleTime in 0..it + LATEST_US) next(ex, keys)
                    keyFor(it, keys)
                }
            }
        }.onFailure { Log.w(Recorder.TAG, "start cut: the search failed", it) }.getOrNull()
        Log.i(Recorder.TAG, "start cut: jump=$jump key=$key, took ${(Recorder.nowUs() - began) / 1000} ms")
        return key
    }

    /** Writes [video] from [cutUs] (from [find]) on into the empty file [out]. Throws on any trouble. */
    fun write(ctx: Context, video: Uri, cutUs: Long, out: FileDescriptor) = open(ctx, video) { ex ->
        val muxer = MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val videoTrack = videoTrack(ex)
            for (i in 0 until ex.trackCount) {
                check(muxer.addTrack(ex.getTrackFormat(i)) == i)
                ex.selectTrack(i)
            }
            muxer.start()
            ex.seekTo(cutUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val info = MediaCodec.BufferInfo()
            var lastVideo = -1L
            for (s in samples(ex)) {
                // From the key frame on every picture counts, also one that is stored a little before it, see [inOrder].
                if (s.timeUs < cutUs && (s.track != videoTrack || lastVideo < 0)) continue
                if (s.track == videoTrack) {
                    if (lastVideo < 0) check(s.timeUs == cutUs && s.key) { "no key frame at $cutUs, but ${s.timeUs} key=${s.key}" }
                    check(inOrder(lastVideo, s.timeUs)) { "pictures out of order" }
                    lastVideo = s.timeUs
                }
                // The same shift for both tracks, or sound and picture get out of step.
                info.set(0, s.data.remaining(), maxOf(s.timeUs - cutUs, 0), if (s.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(s.track, s.data, info)
            }
            check(lastVideo >= 0) { "no picture written" }
            muxer.stop()
            out.sync()
        } finally {
            runCatching { muxer.release() }
        }
    }

    /**
     * Two pictures only microseconds apart can get the same time in the MP4 file. The second one can even be stored a
     * little before the first, because Android's writer moves a picture up to 0.1 ms. Only a bigger step back is wrong.
     */
    fun inOrder(lastUs: Long, timeUs: Long) = timeUs >= lastUs - ROUNDING_US

    /**
     * True if [cut] holds everything that [full] has from [cutUs] on. Compares every byte: a read error looks like the
     * end of the video to [write], and not every Android version reports a write error.
     */
    fun verify(ctx: Context, full: Uri, cut: Uri, cutUs: Long): Boolean {
        val began = Recorder.nowUs()
        val ok = runCatching {
            open(ctx, full) { a -> open(ctx, cut) { b -> a.trackCount == b.trackCount && (0 until a.trackCount).all { sameTrack(a, b, it, cutUs) } } }
        }.onFailure { Log.w(Recorder.TAG, "start cut: the check failed", it) }.getOrDefault(false)
        Log.i(Recorder.TAG, "start cut: checked, ok=$ok, took ${(Recorder.nowUs() - began) / 1000} ms")
        return ok
    }

    private fun sameTrack(full: MediaExtractor, cut: MediaExtractor, track: Int, cutUs: Long): Boolean {
        val f = full.getTrackFormat(track)
        val c = cut.getTrackFormat(track)
        if (f.getString(MediaFormat.KEY_MIME) != c.getString(MediaFormat.KEY_MIME)) return false
        if (listOf("csd-0", "csd-1").any { f.getByteBuffer(it) != c.getByteBuffer(it) }) return false
        full.selectTrack(track)
        cut.selectTrack(track)
        if (track == videoTrack(full) && cut.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC == 0) return false
        full.seekTo(f.getLong(MediaFormat.KEY_DURATION), MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        val lastKeyUs = full.sampleTime
        full.seekTo(cutUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        val same = isRest(samples(full), samples(cut), cutUs, lastKeyUs)
        full.unselectTrack(track)
        cut.unselectTrack(track)
        return same
    }

    /**
     * [cut] must be [full] from [cutUs] on, and [full] must have been read at least up to its last key frame.
     * [lastKeyUs] is -1 when that one cannot be read: then nothing is proven.
     */
    fun isRest(full: Sequence<Sample>, cut: Sequence<Sample>, cutUs: Long, lastKeyUs: Long): Boolean {
        val rest = cut.iterator()
        var last = Long.MIN_VALUE
        for (f in full) {
            if (last < cutUs && f.timeUs < cutUs) continue // like [write]: only before the first one that counts
            if (!rest.hasNext()) return false
            val c = rest.next()
            if (abs(f.timeUs - cutUs - c.timeUs) > ROUNDING_US || f.key != c.key || f.data != c.data) return false
            last = maxOf(last, f.timeUs)
        }
        return lastKeyUs >= cutUs && last >= lastKeyUs && !rest.hasNext()
    }

    /** The first key frame at or after the jump, or the last one before it if that is too late. Null: nothing to cut off. */
    fun keyFor(jumpUs: Long, keys: List<Long>): Long? {
        val key = keys.firstOrNull { it in jumpUs..jumpUs + LATEST_US } ?: keys.lastOrNull { it < jumpUs }
        return key?.takeIf { it > keys.first() }
    }

    /** Shows the start of the video to [StartLine], every picture of it. [keys] gets the times of the key frames read. */
    private fun jumpUs(ex: MediaExtractor, keys: MutableList<Long>, deadline: Long): Long? {
        val track = videoTrack(ex)
        val format = ex.getTrackFormat(track)
        ex.selectTrack(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatYUV420Flexible)
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var line: StartLine? = null
            var allIn = false
            while (true) {
                check(Recorder.nowUs() < deadline) { "out of time" }
                while (!allIn) {
                    val i = codec.dequeueInputBuffer(0)
                    if (i < 0) break
                    val size = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                    allIn = size < 0
                    codec.queueInputBuffer(i, 0, maxOf(size, 0), maxOf(ex.sampleTime, 0), if (allIn) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    if (!allIn) next(ex, keys)
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o < 0) continue
                var more = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0
                if (info.size > 0) {
                    val image = checkNotNull(codec.getOutputImage(o)) { "the decoder gives no readable pictures" }
                    val crop = image.cropRect
                    val y = image.planes[0]
                    val l = line ?: StartLine(crop.width(), crop.height()).also { line = it }
                    val offset = crop.top * y.rowStride + crop.left * y.pixelStride
                    if (!l.add(info.presentationTimeUs, y.buffer, y.rowStride, y.pixelStride, offset)) more = false
                }
                codec.releaseOutputBuffer(o, false)
                if (!more) return line?.jumpUs()
            }
        } finally {
            codec.release()
        }
    }

    private fun next(ex: MediaExtractor, keys: MutableList<Long>) {
        if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) keys += ex.sampleTime
        ex.advance()
    }

    private fun videoTrack(ex: MediaExtractor) =
        (0 until ex.trackCount).single { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }

    /** All samples from here on, of the selected tracks. */
    private fun samples(ex: MediaExtractor): Sequence<Sample> = sequence {
        var buf = ByteBuffer.allocateDirect(1 shl 20)
        while (ex.sampleTrackIndex >= 0) {
            if (ex.sampleSize > buf.capacity()) buf = ByteBuffer.allocateDirect(ex.sampleSize.toInt())
            buf.clear()
            buf.limit(ex.readSampleData(buf, 0))
            yield(Sample(ex.sampleTrackIndex, ex.sampleTime, ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0, buf))
            ex.advance()
        }
    }

    private inline fun <T> open(ctx: Context, video: Uri, use: (MediaExtractor) -> T): T {
        val ex = MediaExtractor()
        try {
            val fd = ctx.contentResolver.openFileDescriptor(video, "r") ?: error("could not open $video")
            fd.use { ex.setDataSource(it.fileDescriptor) }
            return use(ex)
        } finally {
            ex.release()
        }
    }
}

/**
 * Says when [Recorder] has to ask for a key frame, so that the start of the video can be cut nearly anywhere.
 * Only the part that [StartLine] searches counts, in the time of the video: hidden parts are not in it.
 */
class StartKeys {
    /** Length of the video so far. */
    private var videoUs = 0L
    private var lastUs = -1L
    private var nextUs = 0L

    /** Call it for every picture that comes out of the encoder. True: ask for a key frame now. */
    fun ask(ptsUs: Long, hidden: Boolean): Boolean {
        if (hidden) {
            lastUs = -1
            return false
        }
        if (lastUs >= 0) videoUs += ptsUs - lastUs
        lastUs = ptsUs
        if (videoUs >= StartLine.SEARCH_US || ptsUs < nextUs) return false
        nextUs = ptsUs + EVERY_US
        return true
    }

    /** Hiding starts and also removes the last [us]. Too much is harmless: it only asks a little longer. */
    fun cutBack(us: Long) {
        videoUs = maxOf(0, videoUs - us)
    }

    private companion object {
        const val EVERY_US = 120_000L
    }
}
