package com.nocturne.rec

import kotlin.math.min
import kotlin.math.roundToInt

/** What the encoder is asked for. [bitrate] is bits per second, without sound. */
data class VideoPlan(val width: Int, val height: Int, val bitrate: Int)

/** What the phone's video encoder accepts. The defaults fit common encoders; [Recorder.encoderLimits] has the real ones. */
class EncoderLimits(
    val widthAlign: Int = 2,
    val heightAlign: Int = 2,
    val clampBitrate: (Int) -> Int = { it },
    val isSizeSupported: (Int, Int) -> Boolean = { _, _ -> true },
)

/**
 * The four steps of the quality slider. The recorder and the "MB per minute" label both use [plan],
 * so the label always shows what the encoder is really asked for.
 */
enum class VideoQuality {
    SMALL, MEDIUM, HIGH, MAX;

    fun plan(screenW: Int, screenH: Int, limits: EncoderLimits): VideoPlan {
        val full = fit(screenW.toDouble(), screenH.toDouble(), limits)
        val picture = if (this == SMALL) small(screenW, screenH, limits) else full
        val bitrate = when (this) {
            // The second part only counts on screens near 720p or below, where the picture hardly shrinks:
            // it keeps Small below Medium there.
            SMALL -> min(picture.bitrate * 0.57, full.bitrate * 0.26)
            MEDIUM -> full.bitrate * 0.42
            HIGH -> full.bitrate * 0.66
            MAX -> full.bitrate.toDouble()
        }
        return picture.copy(bitrate = limits.clampBitrate(bitrate.roundToInt()))
    }

    companion object {
        const val AUDIO_BPS = 192_000
        private const val SMALL_SIDE = 720
        private val FALLBACK = VideoPlan(720, 1280, 6_000_000)

        /** The step saved by the slider (0..3); anything else counts as the nearest step. */
        fun of(step: Int): VideoQuality = entries[step.coerceIn(entries.indices)]

        /** File size of one minute, with sound. */
        fun mbPerMinute(videoBps: Int): Int = ((videoBps.toLong() + AUDIO_BPS) * 60 / 8 / 1_000_000.0).roundToInt()

        private fun small(w: Int, h: Int, limits: EncoderLimits): VideoPlan {
            val side = min(w, h)
            if (side <= SMALL_SIDE) return fit(w.toDouble(), h.toDouble(), limits)
            return fit(w * SMALL_SIDE / side.toDouble(), h * SMALL_SIDE / side.toDouble(), limits)
        }

        /** The biggest size of this shape, up to [w] x [h], that the encoder takes, with the bitrate of step Max. */
        private fun fit(w: Double, h: Double, limits: EncoderLimits): VideoPlan {
            var scale = 1.0
            while (scale > 0.2) {
                val aw = align(w * scale, limits.widthAlign)
                val ah = align(h * scale, limits.heightAlign)
                if (limits.isSizeSupported(aw, ah)) return VideoPlan(aw, ah, (aw.toLong() * ah * 30 * 15 / 100).toInt())
                scale -= 0.05
            }
            return FALLBACK
        }

        private fun align(v: Double, a: Int): Int = maxOf(a, (v.toInt() / a) * a)
    }
}