package com.nocturne.rec

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService

/** Shared, process-wide recording state. Changes are pushed to the tiles and to listeners on the main thread. */
object RecState {
    @Volatile var recording = false
        private set
    /** True while the record button floats on screen and waits for a tap. Nothing is recorded yet. */
    @Volatile var ready = false
        private set
    /** True after Stop while the start of the saved video is being cut. A new recording waits for that. */
    @Volatile var cutting = false
        private set
    /** Something to stop, cancel or wait for: the big button and the Record tile do not start a new recording. */
    val active get() = recording || ready || cutting
    @Volatile var paused = false
        private set
    /** True while the pull-down menu (or another system panel) covers the screen. Set by [ShadeWatcher]. */
    @Volatile var shadeOpen = false
        private set

    /** True while Nocturne's own screen is in front (it is cut from the video, e.g. when stopping from the app). */
    @Volatile var appOpen = false
        private set

    /**
     * Set from onResume / onPause of every Nocturne screen (main screen and player). Moving between them gives a
     * short false then true; the recorder's hide rewind covers that gap (CutGateTest.quickShowThenHideLeavesNoGap).
     */
    fun setAppOpen(ctx: Context, open: Boolean) {
        if (appOpen == open) return
        appOpen = open
        notifyAll(ctx)
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun set(
        ctx: Context, recording: Boolean = this.recording, paused: Boolean = this.paused, ready: Boolean = this.ready,
        cutting: Boolean = this.cutting,
    ) {
        this.recording = recording
        this.cutting = cutting
        this.ready = ready && !recording
        this.paused = paused && recording
        notifyAll(ctx)
    }

    fun setShade(ctx: Context, open: Boolean) {
        if (shadeOpen == open) return
        shadeOpen = open
        notifyAll(ctx)
    }

    private fun notifyAll(ctx: Context) {
        val app = ctx.applicationContext
        main.post {
            listeners.toList().forEach { it() }
            TileService.requestListeningState(app, ComponentName(app, RecTile::class.java))
            TileService.requestListeningState(app, ComponentName(app, PauseTile::class.java))
        }
    }
}

object Screen {
    /** Full physical screen size in pixels, including system bars, in the current rotation. */
    fun size(ctx: Context): Pair<Int, Int> {
        val dm = ctx.getSystemService(android.hardware.display.DisplayManager::class.java)
        val p = android.graphics.Point()
        @Suppress("DEPRECATION")
        dm.getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealSize(p)
        return p.x to p.y
    }

    fun dpi(ctx: Context): Int = ctx.resources.displayMetrics.densityDpi
}

object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("nocturne", Context.MODE_PRIVATE)

    fun phoneSound(ctx: Context) = p(ctx).getBoolean("phoneSound", true)
    fun mic(ctx: Context) = p(ctx).getBoolean("mic", true)
    fun bubble(ctx: Context) = p(ctx).getBoolean("bubble", true)
    fun bubblePausesClip(ctx: Context) = p(ctx).getBoolean("bubblePausesClip", true)

    /** Cut the start of a new recording, see [FullVersions]. */
    fun startCut(ctx: Context) = FullVersions.supported && p(ctx).getBoolean("startCut", true)

    /** Step of the quality slider. A recording reads it once, when it starts. */
    fun videoQuality(ctx: Context) = VideoQuality.of(p(ctx).getInt("videoQuality", VideoQuality.MEDIUM.ordinal))

    /** Your bubble size, fraction of the screen's short side. */
    fun bubbleSize(ctx: Context) = BubbleSize.clampSmall(p(ctx).getFloat("bubbleSize", BubbleSize.SMALL_DEFAULT))
    /** React size, fraction of the short side. Not clamped here: callers clamp it with [BubbleSize.clampBig]. */
    fun bubbleBigSize(ctx: Context) = p(ctx).getFloat("bubbleBigSize", BubbleSize.BIG_DEFAULT)

    /** Remembered bubble center (fractions of screen width, height), or null when none was saved yet. */
    fun bubbleSpot(ctx: Context): Pair<Float, Float>? = p(ctx).let {
        if (it.contains("bubbleX") && it.contains("bubbleY")) it.getFloat("bubbleX", 0f) to it.getFloat("bubbleY", 0f) else null
    }
    fun setBubbleSpot(ctx: Context, fx: Float, fy: Float) = p(ctx).edit().putFloat("bubbleX", fx).putFloat("bubbleY", fy).apply()

    /** Remembered place of the hidden bar: at the right edge or not, center height as a fraction of the screen. */
    fun barSpot(ctx: Context): Pair<Boolean, Float>? = p(ctx).let {
        if (it.contains("barY")) it.getBoolean("barRight", true) to it.getFloat("barY", 0f) else null
    }
    fun setBarSpot(ctx: Context, right: Boolean, fy: Float) = p(ctx).edit().putBoolean("barRight", right).putFloat("barY", fy).apply()

    fun set(ctx: Context, key: String, value: Boolean) = p(ctx).edit().putBoolean(key, value).apply()
    fun setInt(ctx: Context, key: String, value: Int) = p(ctx).edit().putInt(key, value).apply()
    fun setFloat(ctx: Context, key: String, value: Float) = p(ctx).edit().putFloat(key, value).apply()
}
