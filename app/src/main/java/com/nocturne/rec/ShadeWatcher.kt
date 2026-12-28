package com.nocturne.rec

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.math.abs

/**
 * Watches the on-screen windows to tell when the pull-down menu (notification shade / quick settings) is open,
 * so the recorder can cut it out. Reads window sizes only, never window contents.
 */
class ShadeWatcher : AccessibilityService() {
    companion object {
        @Volatile var connected = false
            private set
        private val main = android.os.Handler(android.os.Looper.getMainLooper())

        private fun resetIfGone(ctx: android.content.Context) = Runnable {
            if (!connected && RecState.shadeOpen) {
                Log.i(Recorder.TAG, "shade watcher still off, menu state reset to closed")
                RecState.setShade(ctx, false)
            }
        }
    }

    private val r = Rect()

    override fun onServiceConnected() {
        connected = true
        Log.i(Recorder.TAG, "shade watcher connected")
        check("connected")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        connected = false
        // Keep the last known menu state: Android briefly unbinds accessibility services (for example while
        // UI test tools run) and rebinds them; on rebind check() corrects the state. Assuming "closed" here
        // let the open menu leak into the video.
        Log.i(Recorder.TAG, "shade watcher unbound (menu open=${RecState.shadeOpen})")
        // But if it stays off (the user turned it off), forget "open", or every later recording is cut away.
        val app = applicationContext
        main.postDelayed(resetIfGone(app), 3_000)
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        check("event ${AccessibilityEvent.eventTypeToString(event.eventType)}")
    }

    override fun onInterrupt() = Unit

    private fun check(why: String) {
        val (sw, sh) = Screen.size(this)
        val list = runCatching { windows }.getOrDefault(emptyList())
        var open = false
        val desc = StringBuilder()
        for (w in list) {
            w.getBoundsInScreen(r)
            val big = w.type == AccessibilityWindowInfo.TYPE_SYSTEM &&
                MenuRule.isMenu(r.left, r.width(), r.height(), sw, sh)
            if (big) open = true
            if (RecState.recording) desc.append(" [type=${w.type} ${r.width()}x${r.height()}@${r.left},${r.top}${if (big) " BIG" else ""}]")
        }
        if (RecState.recording) Log.d(Recorder.TAG, "shade check ($why): open=$open on ${sw}x$sh$desc")
        RecState.setShade(this, open)
    }
}

/**
 * Tells the pull-down menu from other system windows by size, free of Android types so JVM tests can check it.
 *
 * Heuristic: a system window that spans (almost) the full width and more than [MIN_HEIGHT] of the height.
 * The status bar, nav bar, heads-up notifications and the narrow volume panel do not match.
 * Android reports the app's own face bubble as a system window too, and a big one is wide enough to match.
 * It is always exactly square and never wider than [BubbleSize.BIG_MAX] of the short side; the menu is not.
 * While the screen turns, Android reports the box around each tilted window, and the box of a tilted status bar is
 * big enough to match. It sticks out of the screen on the left or on the right; the menu does so on neither or both.
 * Except when the screen size already reads turned or unfolded and the open menu is still listed at its old size: that
 * menu can stick out on the right only. It starts exactly at the left edge; a tilted window almost never does.
 * After a turn it is also as high as the screen is wide; a tilted bar is lower, and a tilted bubble is square.
 */
object MenuRule {
    private const val MIN_HEIGHT = 0.2
    private const val MIN_WIDTH = 0.9

    /** [w] x [h] at [left]: a system window on a screen of [sw] x [sh] pixels. */
    fun isMenu(left: Int, w: Int, h: Int, sw: Int, sh: Int): Boolean {
        val bubble = w == h && w <= BubbleSize.px(BubbleSize.BIG_MAX, minOf(sw, sh))
        val barOrBubble = h < sw || abs(w - h) <= 2 // 2: rounding
        val tilted = h < sh && barOrBubble && left != 0 && (left < 0) != (left + w > sw)
        return !bubble && !tilted && w >= sw * MIN_WIDTH && h >= sh * MIN_HEIGHT
    }
}
