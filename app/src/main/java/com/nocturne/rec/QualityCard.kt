package com.nocturne.rec

import android.app.Activity
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat

/** The "Video quality" slider on the RECORD tab. Saved to the "videoQuality" pref; used from the next recording on. */
class QualityCard(private val activity: Activity, root: View) {
    private val label: TextView = root.findViewById(R.id.quality_label)
    private val bar: SeekBar = root.findViewById(R.id.quality)
    private val size: TextView = root.findViewById(R.id.quality_size)
    private val names = activity.resources.getStringArray(R.array.quality_steps)
    private var limits = EncoderLimits()

    init {
        bar.progress = Prefs.videoQuality(activity).ordinal
        show(bar.progress)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                show(p)
                if (fromUser) Prefs.setInt(activity, "videoQuality", p)
            }
            override fun onStartTrackingTouch(s: SeekBar) = Unit
            override fun onStopTrackingTouch(s: SeekBar) = Unit
        })
        // Opening an encoder to ask for its limits can take a moment, so not on the main thread.
        Thread({
            runCatching { Recorder.encoderLimits }.onSuccess { activity.runOnUiThread { limits = it; show(bar.progress) } }
        }, "nocturne-limits").start()
    }

    private fun show(step: Int) {
        val (w, h) = Screen.size(activity)
        val mb = VideoQuality.mbPerMinute(VideoQuality.of(step).plan(w, h, limits).bitrate)
        label.text = names[step]
        size.text = activity.getString(R.string.quality_size, mb)
        // Through ViewCompat because the platform call needs Android 11.
        ViewCompat.setStateDescription(bar, activity.getString(R.string.quality_state, names[step], mb))
    }
}