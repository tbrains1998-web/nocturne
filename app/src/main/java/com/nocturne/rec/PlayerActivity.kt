package com.nocturne.rec

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams

/** Full-screen player for one recording. */
class PlayerActivity : Activity() {
    private lateinit var video: VideoView
    private lateinit var controller: MediaController
    private var position = 0 // ms; survives rotation (configChanges keeps us alive) and process death (saved state)
    private var playOnResume = true // false once the user paused, so coming back does not start it again

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        @Suppress("DEPRECATION")
        val uri = intent.getParcelableExtra<Uri>(EXTRA_URI)
        if (uri == null) {
            failed(null)
            return
        }
        position = savedInstanceState?.getInt(KEY_POS) ?: 0
        playOnResume = savedInstanceState?.getBoolean(KEY_PLAY) ?: true

        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        // The controls are a separate window that Android keeps out of the camera cutout, but this screen draws
        // under it; in landscape they came out cutout-width too wide and the end time was cut. Their anchor (not
        // the video) stays clear of the cutout.
        val anchor = findViewById<View>(R.id.player_box)
        ViewCompat.setOnApplyWindowInsetsListener(anchor) { box, insets ->
            val cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val side = maxOf(cut.left, cut.right) // same on both sides, so the video stays centred
            box.updateLayoutParams<ViewGroup.MarginLayoutParams> { leftMargin = side; rightMargin = side }
            insets
        }

        video = findViewById(R.id.player_video)
        controller = MediaController(this)
        video.setMediaController(controller)
        // VideoView re-anchors the controls to its full-screen parent on every (re)open, before this runs; move
        // them back to the cutout-free anchor. VideoView shows the controls itself only when the video size is
        // already known; show them on every open.
        video.setOnPreparedListener {
            controller.setAnchorView(anchor)
            controller.show()
        }
        video.setOnErrorListener { _, what, extra ->
            failed("what=$what extra=$extra")
            true
        }
        video.setVideoURI(uri)
    }

    override fun onResume() {
        super.onResume()
        RecState.setAppOpen(this, true) // Nocturne's own screen: cut from a running recording, like the main screen
        if (!::video.isInitialized) return
        video.seekTo(position)
        if (playOnResume) video.start()
    }

    override fun onPause() {
        if (::video.isInitialized) {
            playOnResume = PlayerRules.playOnResume(video.isPlaying, video.currentPosition, playOnResume)
            // Before the video is ready currentPosition is 0; keep the saved spot then.
            if (video.currentPosition > 0) position = video.currentPosition
            video.pause()
        }
        RecState.setAppOpen(this, false)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_POS, position)
        outState.putBoolean(KEY_PLAY, playOnResume)
    }

    override fun onDestroy() {
        if (::video.isInitialized) {
            controller.hide() // its popup window would otherwise leak
            video.stopPlayback()
        }
        super.onDestroy()
    }

    private fun failed(why: String?) {
        Log.e("Nocturne", "could not play: $why")
        Toast.makeText(this, R.string.play_failed, Toast.LENGTH_SHORT).show()
        finish()
    }

    companion object {
        const val EXTRA_URI = "uri"
        private const val KEY_POS = "pos"
        private const val KEY_PLAY = "play"
    }
}

/** Plain player rules, kept free of Android objects so JVM tests can check them. */
object PlayerRules {
    /** Whether to play again on resume, decided when the screen is left. Before the video is ready (0 ms, not playing) keep [before]. */
    fun playOnResume(wasPlaying: Boolean, positionMs: Int, before: Boolean): Boolean =
        if (wasPlaying || positionMs > 0) wasPlaying else before
}
