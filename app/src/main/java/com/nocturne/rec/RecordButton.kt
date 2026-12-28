package com.nocturne.rec

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import kotlin.math.abs

/**
 * Small red button that floats over other apps before a recording. A tap calls [onTap]; a drag only moves it.
 * [hide] it before anything is captured: it must never be in the video.
 */
class RecordButton(private val ctx: Context, onTap: () -> Unit) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val d = (56 * ctx.resources.displayMetrics.density).toInt() // the whole circle takes touches (48dp is the minimum)
    private val lp = Floating.params().apply { width = d; height = d }

    @SuppressLint("ClickableViewAccessibility") // DragTap calls performClick
    private val view = ImageButton(ctx).apply {
        setBackgroundResource(R.drawable.btn_float)
        contentDescription = ctx.getString(R.string.record_button)
        isSoundEffectsEnabled = false // recording starts right after the tap, so the microphone might catch the click
        setOnClickListener { onTap() } // also what a screen reader's double tap calls
        setOnTouchListener(DragTap())
    }

    /** Starts at the left edge, halfway down: the bubble's own first spot is on the right. */
    fun show() {
        val a = Floating.area(ctx)
        moveTo(a.left + (a.right - a.left) / 20, (a.top + a.bottom - d) / 2, a)
        wm.addView(view, lp)
        ctx.registerComponentCallbacks(rotation)
        Log.i(Recorder.TAG, "record button shown (${lp.x},${lp.y} d=$d) area=$a")
    }

    fun hide() {
        runCatching { ctx.unregisterComponentCallbacks(rotation) }
        // Immediate: the window is gone when this returns, not on a later turn of the main thread.
        runCatching { wm.removeViewImmediate(view) }.onSuccess { Log.i(Recorder.TAG, "record button removed") }
    }

    private fun moveTo(x: Int, y: Int, a: Area) {
        lp.x = PinchMath.clamp(x, d, a.left, a.right)
        lp.y = PinchMath.clamp(y, d, a.top, a.bottom)
    }

    /** When the screen turns, pull the button back inside the new screen bounds. */
    private val rotation = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            view.post {
                moveTo(lp.x, lp.y, Floating.area(ctx))
                runCatching { wm.updateViewLayout(view, lp) }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    /** Same tap / drag rule as the bubble: once the finger moved past the touch slop, it is a drag and never a tap. */
    private inner class DragTap : View.OnTouchListener {
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false
        private var allowed = Area(0, 0, 0, 0)

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; dragging = false
                    allowed = Floating.area(ctx)
                    v.isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx) > slop || abs(dy) > slop) dragging = true
                    if (dragging) {
                        moveTo(startX + dx.toInt(), startY + dy.toInt(), allowed)
                        wm.updateViewLayout(view, lp)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    if (dragging) Log.i(Recorder.TAG, "record button dragged to (${lp.x},${lp.y})") else v.performClick()
                }
                MotionEvent.ACTION_CANCEL -> v.isPressed = false
            }
            return true
        }
    }
}
