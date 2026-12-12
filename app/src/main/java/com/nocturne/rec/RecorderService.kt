package com.nocturne.rec

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Foreground service that owns one recording: screen capture, sound, the face bubble and the notification. */
class RecorderService : LifecycleService() {
    companion object {
        const val ACTION_START = "com.nocturne.rec.START"
        const val ACTION_TOGGLE_PAUSE = "com.nocturne.rec.TOGGLE_PAUSE"
        const val ACTION_STOP = "com.nocturne.rec.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"

        private const val CHANNEL = "rec"
        private const val NOTIF_ID = 1

        // How far back to cut when the menu opens, and how long to keep cutting after it closes (microseconds).
        // With the menu watcher on we know the moment it opens; without it we can only guess from button presses.
        private const val WATCHED_REWIND = 350_000L
        private const val WATCHED_TAIL = 250_000L
        private const val BLIND_REWIND = 1_500_000L
        private const val BLIND_TAIL = 900_000L

        fun intent(ctx: Context, action: String) = Intent(ctx, RecorderService::class.java).setAction(action)
    }

    private val main = Handler(Looper.getMainLooper())
    private var recorder: Recorder? = null
    private var projection: MediaProjection? = null
    private var bubble: Bubble? = null
    private var uri: Uri? = null
    private var pfd: ParcelFileDescriptor? = null
    private var hidden = false
    private var stopping = false
    private val stateListener: () -> Unit = { applyHidden(); updateNotification() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_TOGGLE_PAUSE -> if (recorder != null) RecState.set(this, paused = !RecState.paused)
            ACTION_STOP -> stopRecording()
        }
        if (recorder == null && !stopping) stopSelf()
        return START_NOT_STICKY
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun start(intent: Intent) {
        if (recorder != null || stopping) return
        val data = IntentCompat.getParcelableExtra(intent, EXTRA_DATA, Intent::class.java) ?: return
        val code = intent.getIntExtra(EXTRA_CODE, 0)

        val canAudio = granted(Manifest.permission.RECORD_AUDIO)
        val wantPhone = Prefs.phoneSound(this) && canAudio
        val wantMic = Prefs.mic(this) && canAudio
        val wantBubble = Prefs.bubble(this) && granted(Manifest.permission.CAMERA) && Settings.canDrawOverlays(this)

        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (wantPhone || wantMic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (wantBubble) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        createChannel()
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), type)

        var rec: Recorder? = null
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val proj = mpm.getMediaProjection(code, data) ?: error("no screen capture permission")
            projection = proj
            // Android 14+ requires a callback before capturing; it also fires when the user stops sharing.
            proj.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { main.post { stopRecording() } }
            }, main)

            val values = ContentValues().apply {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                put(MediaStore.Video.Media.DISPLAY_NAME, "Nocturne_$stamp.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Nocturne")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val u = contentResolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: error("could not create the video file")
            uri = u
            val fd = contentResolver.openFileDescriptor(u, "rw") ?: error("could not open the video file")
            pfd = fd

            val (w, h) = Screen.size(this)
            val r = Recorder(proj, w, h, Screen.dpi(this), wantPhone, wantMic, fd.fileDescriptor)
            rec = r
            r.start()
            recorder = r
            if (wantPhone && !r.hasPhoneSound) toast(getString(R.string.no_phone_sound))
        } catch (e: Exception) {
            Log.e(Recorder.TAG, "could not start recording", e)
            runCatching { rec?.stop() } // frees encoders, sound inputs and threads from a half-done start
            toast(getString(R.string.start_failed, e.message ?: e.javaClass.simpleName))
            cleanup(saved = false)
            stopSelf()
            return
        }

        if (wantBubble) bubble = Bubble(this, this).also { runCatching { it.show() } }
        hidden = false
        RecState.addListener(stateListener)
        RecState.set(this, recording = true, paused = false)
    }

    /** Cuts the video while paused or while the pull-down menu is open. */
    private fun applyHidden() {
        val rec = recorder ?: return
        val want = RecState.paused || RecState.shadeOpen || RecState.appOpen
        if (want == hidden) return
        hidden = want
        val watched = ShadeWatcher.connected
        rec.setHidden(want, if (watched) WATCHED_REWIND else BLIND_REWIND, if (watched) WATCHED_TAIL else BLIND_TAIL)
    }

    private fun stopRecording() {
        val rec = recorder ?: return
        if (stopping) return
        stopping = true
        recorder = null
        RecState.removeListener(stateListener)
        // Cut the last moment (reaching for the stop button) unless it is already being cut.
        if (!hidden) rec.setHidden(true, if (ShadeWatcher.connected) WATCHED_REWIND else BLIND_REWIND, 0)
        bubble?.hide()
        bubble = null
        Thread({
            val ok = runCatching { rec.stop() }.onFailure { Log.e(Recorder.TAG, "stop failed", it) }.getOrDefault(false)
            main.post {
                cleanup(saved = ok)
                // Only now is a new recording allowed to start.
                RecState.set(this, recording = false, paused = false)
                toast(getString(if (ok) R.string.saved else R.string.nothing_saved))
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopping = false
                stopSelf()
            }
        }, "nocturne-stop").start()
    }

    private fun cleanup(saved: Boolean) {
        runCatching { projection?.stop() }
        projection = null
        runCatching { pfd?.close() }
        pfd = null
        uri?.let { u ->
            runCatching {
                if (saved) {
                    contentResolver.update(u, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
                } else {
                    contentResolver.delete(u, null, null)
                }
            }.onFailure { Log.e(Recorder.TAG, "could not finish the video file", it) }
        }
        uri = null
    }

    override fun onDestroy() {
        RecState.removeListener(stateListener)
        recorder?.let { rec ->
            // Killed mid-recording: try to keep what was recorded.
            recorder = null
            bubble?.hide()
            val ok = runCatching { rec.stop() }.getOrDefault(false)
            cleanup(saved = ok)
            RecState.set(this, recording = false, paused = false)
        }
        super.onDestroy()
    }

    // ---- notification ----

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            },
        )
    }

    private fun pi(action: String, req: Int) = PendingIntent.getService(
        this, req, intent(this, action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun buildNotification(): Notification {
        val paused = RecState.paused
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile_rec)
            .setContentTitle(getString(if (paused) R.string.notif_paused else R.string.notif_recording))
            .setContentText(getString(R.string.notif_hint))
            .setColor(ContextCompat.getColor(this, R.color.blood))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(
                if (paused) R.drawable.ic_tile_rec else R.drawable.ic_tile_pause,
                getString(if (paused) R.string.resume else R.string.pause),
                pi(ACTION_TOGGLE_PAUSE, 1),
            )
            .addAction(R.drawable.ic_stop, getString(R.string.stop), pi(ACTION_STOP, 2))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun updateNotification() {
        if (recorder == null) return
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification()) }
    }

    private fun toast(msg: String) = main.post { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }
}
