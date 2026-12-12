package com.nocturne.rec

import android.app.Activity
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * The "Bubble size" slider and live preview on the RECORD tab. The slider is your (small) size in percent
 * of the screen's short side, saved to the same "bubbleSize" pref that a pinch on the bubble writes.
 */
class BubbleSizeCard(activity: Activity, root: View) {
    private val label: TextView = root.findViewById(R.id.bubble_size_label)
    private val bar: SeekBar = root.findViewById(R.id.bubble_size)
    private val box: View = root.findViewById(R.id.bubble_preview_box)
    private val dot: View = root.findViewById(R.id.bubble_preview)

    init {
        bar.progress = percent(activity)
        show(bar.progress)
        // The box has no height until laid out, and none while its page is hidden (app reopened on
        // RECORDINGS): size the circle each time the box gets a new height.
        box.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) box.post { show(bar.progress) }
        }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                show(p)
                if (fromUser) Prefs.setFloat(activity, "bubbleSize", BubbleSize.clampSmall(p / 100f))
            }
            override fun onStartTrackingTouch(s: SeekBar) = Unit
            override fun onStopTrackingTouch(s: SeekBar) = Unit
        })
        // A pinch during recording changes the size while this screen is in the background: reload on return.
        root.viewTreeObserver.addOnWindowFocusChangeListener { focused -> if (focused) bar.progress = percent(activity) }
    }

    private fun percent(activity: Activity) = (Prefs.bubbleSize(activity) * 100).roundToInt()

    private fun show(p: Int) {
        label.text = label.context.getString(R.string.bubble_size_label, p)
        // The box stands for the screen's short side at the 60% maximum.
        val d = box.height * p / 60
        if (d > 0 && dot.layoutParams.width != d) {
            dot.layoutParams = dot.layoutParams.apply { width = d; height = d }
        }
    }
}
