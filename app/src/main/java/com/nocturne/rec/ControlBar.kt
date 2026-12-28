package com.nocturne.rec

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.ImageButton
import androidx.core.content.ContextCompat
import kotlin.math.abs

/**
 * Pause and Stop at the screen edge for the whole recording: on the screen, but not in the video. A drag moves them
 * along the edge or to the other one.
 *
 * The window itself stays empty. The picture is drawn on a [SurfaceView], whose layer gets a flag that makes Android
 * leave it out of screen captures. Nothing is drawn before that flag is set; if it cannot be set, the bar goes away.
 */
class ControlBar(private val ctx: Context, private val onPause: () -> Unit, private val onStop: () -> Unit) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val accessibility = ctx.getSystemService(AccessibilityManager::class.java)
    private val density = ctx.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())
    private val lp = Floating.params().apply {
        title = "Nocturne controls"
        width = dp(BarRules.BAR_W)
        height = dp(BarRules.BAR_H)
    }

    private var area = Area(0, 0, 0, 0)
    private var screenH = 1
    private var right = true
    /** Center height as a fraction of the screen height, so it survives a turn of the screen. */
    private var centerY = 0f
    private var shownAt = 0L
    private var paused = false
    /** The current surface has the flag, so it may be drawn on. */
    private var flagged = false

    private val surface = SurfaceView(ctx).apply {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(Layer())
    }
    private val pause = key(R.string.pause) { onPause() }
    private val stop = key(R.string.stop) { onStop() }

    private val root = FrameLayout(ctx).apply {
        isMotionEventSplittingEnabled = false // one gesture at a time
        addView(surface, FrameLayout.LayoutParams(-1, -1))
        addView(pause, FrameLayout.LayoutParams(-1, dp(BarRules.BAR_H / 2)))
        addView(stop, FrameLayout.LayoutParams(-1, dp(BarRules.BAR_H / 2)).apply { topMargin = dp(BarRules.BAR_H / 2) })
    }

    private fun dp(v: Int) = (v * density).toInt()

    /**
     * Sees touches and has a name for accessibility services, but draws nothing: anything drawn in the window is in the
     * video. Android itself would draw a screen reader's focus frame there, so the bar is not used with one ([canShow]).
     */
    @SuppressLint("ClickableViewAccessibility") // DragTap calls performClick
    private fun key(name: Int, press: () -> Unit) = ImageButton(ctx).apply {
        background = null
        contentDescription = ctx.getString(name)
        isSoundEffectsEnabled = false // the microphone would record the touch click
        setOnClickListener { press() } // also what Switch Access and Voice Access call
        setOnTouchListener(DragTap())
    }

    /** [bubble]: where the face bubble is now, so the first spot does not cover it. */
    fun show(bubble: Area?) {
        measure()
        val spot = Prefs.barSpot(ctx)
        val (side, y) = BarRules.start(spot, screenH, lp.width, lp.height, area, bubble)
        right = side
        centerY = y.toFloat() / screenH
        layout()
        wm.addView(root, lp)
        shownAt = SystemClock.uptimeMillis()
        ctx.registerComponentCallbacks(rotation)
        accessibility.addTouchExplorationStateChangeListener(screenReader)
        Log.i(Recorder.TAG, "bar shown (${lp.x},${lp.y} ${lp.width}x${lp.height}) spot=$spot area=$area bubble=$bubble")
    }

    /** Safe to call more than once. */
    fun hide() {
        runCatching { ctx.unregisterComponentCallbacks(rotation) }
        accessibility.removeTouchExplorationStateChangeListener(screenReader)
        runCatching { wm.removeViewImmediate(root) }.onSuccess { Log.i(Recorder.TAG, "bar removed") }
    }

    private val screenReader = AccessibilityManager.TouchExplorationStateChangeListener { on ->
        if (on) {
            Log.i(Recorder.TAG, "screen reader turned on, so no bar")
            hide()
        }
    }

    fun setPaused(value: Boolean) {
        if (paused == value) return
        paused = value
        pause.contentDescription = ctx.getString(if (value) R.string.resume else R.string.pause)
        draw()
    }

    /**
     * Makes Android capture the screen once more. A still screen gives no new frames, so after a cut the video would
     * keep showing the picture from before it. The window is empty, so its tiny change of opacity cannot be seen.
     */
    fun refreshVideo() {
        lp.alpha = if (lp.alpha == 1f) 0.99f else 1f
        runCatching { wm.updateViewLayout(root, lp) }
            .onSuccess { Log.i(Recorder.TAG, "new frame asked for at ${Recorder.nowUs()}") }
    }

    // ---- place ----

    private fun measure() {
        area = Floating.area(ctx)
        screenH = Screen.size(ctx).second
    }

    /** Puts the place into [lp]. */
    private fun layout() {
        val (x, y) = BarRules.place(right, (centerY * screenH).toInt(), lp.width, lp.height, area)
        lp.x = x
        lp.y = y
        // The edge is also where Android's back swipe starts; without this, dragging the bar inwards goes back.
        root.systemGestureExclusionRects = listOf(Rect(0, 0, lp.width, lp.height))
    }

    private fun update() {
        layout()
        runCatching { wm.updateViewLayout(root, lp) }
    }

    private val rotation = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            root.post { measure(); update() }
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    /** Same tap / drag rule as the bubble: once the finger moved past the touch slop, it is a drag and never a tap. */
    private inner class DragTap : View.OnTouchListener {
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startY = 0
        private var dragging = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startY = lp.y; dragging = false
                    measure()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - downY
                    if (abs(e.rawX - downX) > slop || abs(dy) > slop) dragging = true
                    if (dragging) {
                        right = BarRules.onRight(e.rawX, area)
                        val top = PinchMath.clamp(startY + dy.toInt(), lp.height, area.top, area.bottom)
                        centerY = (top + lp.height / 2f) / screenH
                        update()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) saveSpot()
                    else if (BarRules.acceptsPress(e.downTime, shownAt, ViewConfiguration.getDoubleTapTimeout())) v.performClick()
                }
                MotionEvent.ACTION_CANCEL -> if (dragging) saveSpot()
            }
            return true
        }
    }

    private fun saveSpot() {
        Prefs.setBarSpot(ctx, right, centerY)
        Log.i(Recorder.TAG, "bar moved to (${lp.x},${lp.y}) right=$right y=$centerY")
    }

    // ---- picture ----

    private inner class Layer : SurfaceHolder.Callback {
        override fun surfaceCreated(h: SurfaceHolder) {
            // Every new surface needs the flag again, and before its first picture.
            runCatching { leaveOutOfCaptures(surface.surfaceControl) }
                .onSuccess { flagged = true; Log.i(Recorder.TAG, "bar hidden flag set (at byte $it)") }
                .onFailure {
                    Log.w(Recorder.TAG, "bar hidden flag failed, so no bar", it)
                    main.post { hide() }
                }
        }

        override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, ht: Int) = draw()
        override fun surfaceDestroyed(h: SurfaceHolder) { flagged = false }
    }

    private fun draw() {
        if (!flagged) return
        val c = surface.holder.lockCanvas() ?: return
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        drawBar(c)
        surface.holder.unlockCanvasAndPost(c)
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun fill(color: Int) = paint.apply { style = Paint.Style.FILL; this.color = ContextCompat.getColor(ctx, color) }
    private fun line(color: Int) = fill(color).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * density }

    private fun drawBar(c: Canvas) {
        val m = 2 * density
        val r = 20 * density
        c.drawRoundRect(m, m, c.width - m, c.height - m, r, r, fill(R.color.void_black))
        c.drawRoundRect(m, m, c.width - m, c.height - m, r, r, line(R.color.blood))
        drawKey(c, c.height / 4f, R.color.crypt, if (paused) R.drawable.ic_tile_rec else R.drawable.ic_tile_pause)
        drawKey(c, c.height * 3 / 4f, R.color.blood_dim, R.drawable.ic_stop)
    }

    private fun drawKey(c: Canvas, y: Float, color: Int, icon: Int) {
        val x = c.width / 2f
        c.drawCircle(x, y, 24 * density, fill(color))
        c.drawCircle(x, y, 24 * density, line(R.color.blood))
        val half = dp(12)
        ContextCompat.getDrawable(ctx, icon)!!.mutate().apply {
            setTint(ContextCompat.getColor(ctx, R.color.bone))
            setBounds(x.toInt() - half, y.toInt() - half, x.toInt() + half, y.toInt() + half)
        }.draw(c)
    }

    /**
     * Sets Android's "skip screenshot" flag on a layer; throws if that is not possible. There is no public call for it,
     * so two written-out transactions that differ only in the public "hidden" flag show where the flags and their mask
     * are stored. The skip flag is written there and the transaction is read back and applied. Returns the byte position.
     */
    @SuppressLint("NewApi") // BarRules.canShow lets only newer versions get here
    private fun leaveOutOfCaptures(layer: SurfaceControl): Int {
        fun written(visible: Boolean) = Parcel.obtain().also {
            SurfaceControl.Transaction().setVisibility(layer, visible).writeToParcel(it, 0)
        }
        fun Parcel.intAt(pos: Int): Int { setDataPosition(pos); return readInt() }

        val shown = written(true)
        val hidden = written(false)
        try {
            val size = minOf(shown.dataSize(), hidden.dataSize())
            val hits = (0..size - 8 step 4).filter {
                shown.intAt(it) == 0 && hidden.intAt(it) == HIDDEN &&
                    shown.intAt(it + 4) == HIDDEN && hidden.intAt(it + 4) == HIDDEN
            }
            check(hits.size == 1) { "flags not found: $hits in ${shown.dataSize()} / ${hidden.dataSize()} bytes" }
            shown.setDataPosition(hits[0])
            shown.writeInt(SKIP_SCREENSHOT)
            shown.writeInt(SKIP_SCREENSHOT or HIDDEN)
            shown.setDataPosition(0)
            SurfaceControl.Transaction.CREATOR.createFromParcel(shown).apply()
            return hits[0]
        } finally {
            shown.recycle()
            hidden.recycle()
        }
    }

    companion object {
        // From Android's own SurfaceControl.java (HIDDEN, SKIP_SCREENSHOT).
        private const val HIDDEN = 0x01
        private const val SKIP_SCREENSHOT = 0x40

        /** Whether this phone, as it is set up now, gets the bar. */
        fun canShow(ctx: Context, canFloat: Boolean = Settings.canDrawOverlays(ctx)): Boolean = BarRules.canShow(
            Build.VERSION.SDK_INT, canFloat, ctx.getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled,
        )
    }
}
