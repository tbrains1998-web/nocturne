package com.nocturne.rec

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Round front-camera bubble floating over everything. It is meant to be in the video.
 * Drag to move. Tap to switch between small and big; when it grows the playing clip is paused
 * (standard media "pause" key), when it shrinks the clip plays again.
 * Pinch with two fingers to resize; the size of the current state (small or big) is remembered.
 */
class Bubble(private val ctx: Context, private val owner: LifecycleOwner) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val ring = (4 * ctx.resources.displayMetrics.density).toInt()
    private var big = false
    /** Where the small bubble was before the last tap-grow; cleared by a drag or pinch. */
    private var smallX: Int? = null
    private var smallY: Int? = null
    private var provider: ProcessCameraProvider? = null
    private var gone = false

    private val preview = PreviewView(ctx).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE // TextureView, so the circle clip works
        scaleType = PreviewView.ScaleType.FILL_CENTER
    }

    private val root = FrameLayout(ctx).apply {
        addView(preview, FrameLayout.LayoutParams(-1, -1).apply { setMargins(ring, ring, ring, ring) })
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.BLACK)
            setStroke(ring, ContextCompat.getColor(ctx, R.color.blood))
        }
        outlineProvider = CircleOutline
        clipToOutline = true
        preview.outlineProvider = CircleOutline
        preview.clipToOutline = true
    }

    private val lp = Floating.params()

    private fun area() = Floating.area(ctx)

    fun show() {
        val (sw, sh) = Screen.size(ctx)
        val a = area()
        val d = smallSize(a)
        lp.width = d
        lp.height = d
        val spot = Prefs.bubbleSpot(ctx)
        val (x, y) = PinchMath.spotToPos(spot?.first, spot?.second, sw, sh, d, a)
        lp.x = x
        lp.y = y
        Log.i(Recorder.TAG, "bubble start ($x,$y d=$d) spot=$spot area=$a screen ${sw}x$sh")
        root.setOnTouchListener(DragTap())
        wm.addView(root, lp)
        ctx.registerComponentCallbacks(rotation)

        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            // Hidden before the camera was ready (a quick cancel): do not turn it on any more.
            if (!gone) runCatching {
                val p = future.get()
                provider = p
                val use = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, use)
            }.onFailure { Log.e(Recorder.TAG, "front camera failed", it) }
        }, ContextCompat.getMainExecutor(ctx))
    }

    /** When the screen turns, pull the bubble back inside the new screen bounds. */
    private val rotation = object : android.content.ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
            root.post {
                val a = area()
                // B20: the size is re-fitted too (the shorter side of the area changes when the screen turns).
                val d = if (big) bigSize(a) else smallSize(a)
                lp.x = PinchMath.recenter(lp.x, lp.width, d, a.left, a.right)
                lp.y = PinchMath.recenter(lp.y, lp.height, d, a.top, a.bottom)
                lp.width = d
                lp.height = d
                Log.i(Recorder.TAG, "bubble turned: (${lp.x},${lp.y} d=${lp.width}) area=$a")
                runCatching { wm.updateViewLayout(root, lp) }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    /** Where the bubble is now, in screen pixels. */
    fun bounds() = Area(lp.x, lp.y, lp.x + lp.width, lp.y + lp.height)

    fun hide() {
        gone = true
        runCatching { ctx.unregisterComponentCallbacks(rotation) }
        runCatching { provider?.unbindAll() }
        runCatching { wm.removeView(root) }
    }

    // Sized from the short side so the bubble always fits, also in landscape.
    private fun side() = Screen.size(ctx).let { minOf(it.first, it.second) }
    private fun smallFraction() = Prefs.bubbleSize(ctx)
    private fun bigFraction() = BubbleSize.clampBig(Prefs.bubbleBigSize(ctx), smallFraction())
    // B20: shown size capped to the area [a]; the saved prefs keep the chosen size.
    private fun smallSize(a: Area) = PinchMath.fit(BubbleSize.px(smallFraction(), side()), a)
    private fun bigSize(a: Area) = PinchMath.fit(BubbleSize.px(bigFraction(), side()), a)

    private fun toggleSize() {
        big = !big
        val a = area()
        val d = if (big) bigSize(a) else smallSize(a)
        // Grow around the bubble's center, kept on screen; shrink back to the spot it grew from.
        val sx = if (big) null else smallX
        val sy = if (big) null else smallY
        if (big) { smallX = lp.x; smallY = lp.y } else { smallX = null; smallY = null }
        lp.x = PinchMath.toggled(lp.x, lp.width, d, a.left, a.right, sx)
        lp.y = PinchMath.toggled(lp.y, lp.height, d, a.top, a.bottom, sy)
        lp.width = d
        lp.height = d
        wm.updateViewLayout(root, lp)
        if (Prefs.bubblePausesClip(ctx)) mediaKey(if (big) KeyEvent.KEYCODE_MEDIA_PAUSE else KeyEvent.KEYCODE_MEDIA_PLAY)
    }

    /** Remember the pinched size for the current state, clamped to its range. */
    private fun savePinchedSize(a: Area) {
        // B20: a pinch that ended at the area cap keeps a bigger saved size.
        val cap = PinchMath.fit(Int.MAX_VALUE, a)
        if (big) {
            val v = BubbleSize.clampBig(PinchMath.pinchedFraction(lp.width, cap, side(), bigFraction()), smallFraction())
            Prefs.setFloat(ctx, "bubbleBigSize", v)
            Log.i(Recorder.TAG, "pinch saved bubbleBigSize=$v (${lp.width}px)")
        } else {
            val v = BubbleSize.clampSmall(PinchMath.pinchedFraction(lp.width, cap, side(), smallFraction()))
            Prefs.setFloat(ctx, "bubbleSize", v)
            Log.i(Recorder.TAG, "pinch saved bubbleSize=$v (${lp.width}px)")
        }
    }

    /** Remember the bubble's center as fractions of the screen, so the next recording starts it there. */
    private fun saveSpot() {
        val (sw, sh) = Screen.size(ctx)
        val (fx, fy) = PinchMath.posToSpot(lp.x, lp.y, lp.width, sw, sh)
        Prefs.setBubbleSpot(ctx, fx, fy)
        Log.i(Recorder.TAG, "bubble spot saved x=$fx y=$fy (${lp.x},${lp.y} d=${lp.width} screen ${sw}x$sh)")
    }

    private fun mediaKey(code: Int) {
        val am = ctx.getSystemService(AudioManager::class.java)
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        Log.i(Recorder.TAG, "media key ${KeyEvent.keyCodeToString(code)} sent")
    }

    /**
     * One finger: drag, or tap if it never moved past the touch slop. Two fingers: pinch to resize.
     * Once a second finger touches, the whole gesture is a pinch: no drag and no tap until all fingers lift.
     * The pinch uses its own finger distance instead of ScaleGestureDetector, because that detector needs the
     * fingers at least 27 mm apart (several hundred pixels on a typical phone), far more than a small bubble (162 px at 15%).
     * The bubble window does not split touches, so the second finger may land outside the bubble.
     */
    private inner class DragTap : View.OnTouchListener {
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false
        private var pinched = false
        private var pinchSpan = 0f
        private var pinchD = 0
        private var pinchX = 0
        private var pinchY = 0
        /** Allowed area, read once per gesture (it asks the window manager). */
        private var allowed = Area(0, 0, 0, 0)

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; dragging = false; pinched = false
                    allowed = area()
                }
                MotionEvent.ACTION_POINTER_DOWN -> { pinched = true; smallX = null; smallY = null; startPinch(e, -1) }
                // A third finger lifted: go on with the two still down, from the current size.
                MotionEvent.ACTION_POINTER_UP -> if (e.pointerCount > 2) startPinch(e, e.actionIndex)
                MotionEvent.ACTION_MOVE -> if (pinched) {
                    if (e.pointerCount >= 2) pinchTo(span(e, -1))
                } else {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) { dragging = true; smallX = null; smallY = null }
                    if (dragging) {
                        lp.x = PinchMath.clamp(startX + dx.toInt(), lp.width, allowed.left, allowed.right)
                        lp.y = PinchMath.clamp(startY + dy.toInt(), lp.height, allowed.top, allowed.bottom)
                        wm.updateViewLayout(root, lp)
                    }
                }
                // A pinch also saves the spot: an edge clamp can move the center, and the next start should match.
                MotionEvent.ACTION_UP -> when {
                    pinched -> { savePinchedSize(allowed); saveSpot() }
                    dragging -> saveSpot()
                    else -> { v.performClick(); toggleSize() }
                }
                // B21: a cancelled drag saves its spot too.
                MotionEvent.ACTION_CANCEL -> when {
                    pinched -> { savePinchedSize(allowed); saveSpot() }
                    dragging -> saveSpot()
                }
            }
            return true
        }

        private fun startPinch(e: MotionEvent, skip: Int) {
            pinchSpan = span(e, skip)
            pinchD = lp.width
            pinchX = lp.x
            pinchY = lp.y
        }

        private fun pinchTo(span: Float) {
            val side = side()
            val minF = if (big) BubbleSize.clampBig(0f, smallFraction()) else BubbleSize.SMALL_MIN
            val maxF = if (big) BubbleSize.BIG_MAX else BubbleSize.SMALL_MAX
            // B20: never bigger than the area; the min gives way if the area is smaller than it.
            val maxD = PinchMath.fit(BubbleSize.px(maxF, side), allowed)
            val d = PinchMath.diameter(pinchD, pinchSpan, span, minOf(BubbleSize.px(minF, side), maxD), maxD)
            if (d == lp.width) return
            // From the pinch start position, so rounding does not make the center wander.
            lp.x = PinchMath.recenter(pinchX, pinchD, d, allowed.left, allowed.right)
            lp.y = PinchMath.recenter(pinchY, pinchD, d, allowed.top, allowed.bottom)
            lp.width = d
            lp.height = d
            wm.updateViewLayout(root, lp)
        }

        /** Distance in screen pixels between the first two fingers, leaving out the finger at [skip]. */
        private fun span(e: MotionEvent, skip: Int): Float {
            val (a, b) = (0 until e.pointerCount).filter { it != skip }
            return hypot(e.getRawX(a) - e.getRawX(b), e.getRawY(a) - e.getRawY(b))
        }
    }

    private object CircleOutline : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
    }
}

/** What the windows that float over other apps (bubble, record button) share. */
object Floating {
    fun params() = WindowManager.LayoutParams(
        0, 0,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        // B18: lay out against the whole screen, so x/y are screen pixels; area() keeps the window off the bars.
        if (Build.VERSION.SDK_INT >= 30) {
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }

    /** Where a floating window may be: the screen minus the status bar, nav bar and camera cutout (screen pixels). */
    fun area(ctx: Context): Area {
        val (sw, sh) = Screen.size(ctx)
        // shortcut: Android 10 has no window-insets query here, so the bubble may cover the bars; add one if Android 10 matters.
        if (Build.VERSION.SDK_INT < 30) return Area(0, 0, sw, sh)
        // Ignoring visibility: the area stays the same when a full-screen app hides the bars.
        val i = ctx.getSystemService(WindowManager::class.java).currentWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        return PinchMath.area(sw, sh, i.left, i.top, i.right, i.bottom)
    }
}

/** Where the bubble may be, in screen pixels: the screen minus the system bars and the camera cutout. */
data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** Pure pinch math, free of Android types so it runs in JVM tests. */
object PinchMath {
    /** The allowed area for a screen [sw] x [sh] with these system bar / cutout insets on each side. */
    fun area(sw: Int, sh: Int, insetLeft: Int, insetTop: Int, insetRight: Int, insetBottom: Int): Area =
        Area(insetLeft, insetTop, sw - insetRight, sh - insetBottom)

    /** B20: diameter [d] capped to the area's shorter side, so the whole bubble fits on screen. */
    fun fit(d: Int, a: Area): Int = minOf(d, a.right - a.left, a.bottom - a.top)

    /**
     * B20: fraction to save after a pinch that ended at diameter [d]. When the pinch ended at the cap [cap],
     * the saved fraction [saved] is kept if it is bigger, so the cap never shrinks the user's chosen size.
     */
    fun pinchedFraction(d: Int, cap: Int, side: Int, saved: Float): Float =
        if (d >= cap) maxOf(d.toFloat() / side, saved) else d.toFloat() / side

    /** Left (or top) edge [pos] of a bubble of diameter [d], kept inside [lo]..[hi]; at [lo] when it does not fit. */
    fun clamp(pos: Int, d: Int, lo: Int, hi: Int): Int = pos.coerceIn(lo, maxOf(lo, hi - d))

    /** New diameter: the start diameter scaled by how the finger distance changed, kept in [minD]..[maxD]. */
    fun diameter(startD: Int, startSpan: Float, span: Float, minD: Int, maxD: Int): Int =
        (startD * span / startSpan.coerceAtLeast(1f)).roundToInt().coerceIn(minD, maxD)

    /** New left (or top) edge so the bubble keeps its center when it changes from [oldD] to [newD], kept in [lo]..[hi]. */
    fun recenter(pos: Int, oldD: Int, newD: Int, lo: Int, hi: Int): Int = clamp(pos + oldD / 2 - newD / 2, newD, lo, hi)

    /**
     * Left (or top) edge after a tap changes the size. [saved] is the edge from before the grow, or null:
     * shrinking straight back returns there, so the edge clamp on grow does not make the bubble wander.
     */
    fun toggled(pos: Int, oldD: Int, newD: Int, lo: Int, hi: Int, saved: Int?): Int =
        saved?.let { clamp(it, newD, lo, hi) } ?: recenter(pos, oldD, newD, lo, hi)

    /**
     * Saved spot (bubble center, fractions of screen width/height) for a bubble of diameter [d]: top-left edge
     * inside [a]. A missing, NaN, infinite or out-of-range spot (bad prefs) counts as no spot: default start.
     */
    fun spotToPos(fx: Float?, fy: Float?, sw: Int, sh: Int, d: Int, a: Area): Pair<Int, Int> =
        // `in 0f..1f` is false for NaN too.
        if (fx == null || fy == null || fx !in 0f..1f || fy !in 0f..1f) start(sw, sh, d, a)
        else Pair(
            clamp((fx * sw - d / 2f).roundToInt(), d, a.left, a.right),
            clamp((fy * sh - d / 2f).roundToInt(), d, a.top, a.bottom),
        )

    /** Bubble center as fractions of the screen, from its top-left edge [x], [y] (screen pixels) and diameter [d]. */
    fun posToSpot(x: Int, y: Int, d: Int, sw: Int, sh: Int): Pair<Float, Float> =
        Pair((x + d / 2f) / sw, (y + d / 2f) / sh)

    /** First position: near the right edge, halfway down the screen, inside [a] (also in landscape at 60%). */
    fun start(sw: Int, sh: Int, d: Int, a: Area): Pair<Int, Int> =
        Pair(clamp(a.right - d - sw / 20, d, a.left, a.right), clamp(sh / 2, d, a.top, a.bottom))
}
