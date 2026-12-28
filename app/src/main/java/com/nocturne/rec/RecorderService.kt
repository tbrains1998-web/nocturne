package com.nocturne.rec

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import com.nocturne.rec.RecordRules.Action
import com.nocturne.rec.RecordRules.Event
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Foreground service that owns one recording: screen capture, sound, the face bubble, the hidden bar and the notification.
 * BEGIN in the app first gets it ready: the screen share is held and [RecordButton] waits for a tap, but no
 * encoder, sound input or file exists yet. [RecordRules] decides what every press or Android event does.
 */
class RecorderService : LifecycleService() {
    companion object {
        const val ACTION_START = "com.nocturne.rec.START"
        const val ACTION_TOGGLE_PAUSE = "com.nocturne.rec.TOGGLE_PAUSE"
        const val ACTION_STOP = "com.nocturne.rec.STOP"
        const val ACTION_RECORD = "com.nocturne.rec.RECORD"
        const val EXTRA_WAIT = "wait"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"

        private const val CHANNEL = "rec"
        private const val NOTIF_ID = 1

        // Android 14+ refuses a screen share that was not used within 5 minutes after the user allowed it
        // (MediaProjectionManagerService.isValid). Give up a little earlier, so a tap never fails because of it.
        private const val READY_LIMIT_MS = 285_000L

        /** The phone is never kept awake longer than this for a start cut, even if Android's decoder hangs. */
        private const val AWAKE_LIMIT_MS = 10 * 60 * 1000L

        private const val STORAGE_CHECK_MS = 2_000L

        fun intent(ctx: Context, action: String) = Intent(ctx, RecorderService::class.java).setAction(action)
    }

    private val main = Handler(Looper.getMainLooper())
    private var recorder: Recorder? = null
    private var projection: MediaProjection? = null
    private var bubble: Bubble? = null
    private var button: RecordButton? = null
    private var bar: ControlBar? = null
    private var uri: Uri? = null
    private var pfd: ParcelFileDescriptor? = null
    private var hidden = false
    private var phase = Phase.IDLE
    // Fixed at BEGIN: the service types are set then, while the app is in front, and must match what is used later.
    private var wantPhone = false
    private var wantMic = false
    private var wantBubble = false
    // Fixed when the recording starts: only a video that was made with many key frames at its start can be cut well.
    private var wantStartCut = false
    private val expire = Runnable { on(Event.EXPIRED) }
    private val watchStorage = object : Runnable {
        override fun run() {
            val rec = recorder ?: return
            if (rec.writeFailed || storageFull()) on(Event.STORAGE_FULL) else main.postDelayed(this, STORAGE_CHECK_MS)
        }
    }
    private var lastToast: Toast? = null
    private val stateListener: () -> Unit = { applyHidden(); updateNotification(); bar?.setPaused(RecState.paused) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> on(if (intent.getBooleanExtra(EXTRA_WAIT, false)) Event.BEGIN else Event.BEGIN_NOW, intent)
            ACTION_RECORD -> on(Event.MENU_RECORD)
            ACTION_TOGGLE_PAUSE -> togglePause(fromBar = false)
            ACTION_STOP -> on(Event.STOP)
        }
        if (phase == Phase.IDLE) stopSelf()
        return START_NOT_STICKY
    }

    /** Everything that starts, cancels or ends a recording comes through here, on the main thread. */
    private fun on(event: Event, intent: Intent? = null) {
        val action = RecordRules.next(phase, event, Settings.canDrawOverlays(this))
        Log.i(Recorder.TAG, "$event while $phase: $action")
        when (action) {
            Action.NOTHING -> Unit
            Action.GET_READY -> if (intent != null) begin(intent, event, wait = true)
            Action.RECORD -> if (intent != null) begin(intent, event, wait = false) else record(event)
            Action.CANCEL -> {
                reset()
                Log.i(Recorder.TAG, "cancelled, nothing was recorded")
                if (event != Event.STOP) toast(getString(R.string.ready_ended))
            }
            Action.FINISH -> stopRecording(event)
        }
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    /** Takes the screen share the user just allowed, then records or shows the button and waits. */
    private fun begin(intent: Intent, event: Event, wait: Boolean) {
        val data = IntentCompat.getParcelableExtra(intent, EXTRA_DATA, Intent::class.java) ?: return
        val code = intent.getIntExtra(EXTRA_CODE, 0)

        val canAudio = granted(Manifest.permission.RECORD_AUDIO)
        wantPhone = Prefs.phoneSound(this) && canAudio
        wantMic = Prefs.mic(this) && canAudio
        wantBubble = Prefs.bubble(this) && granted(Manifest.permission.CAMERA) && Settings.canDrawOverlays(this)

        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (wantPhone || wantMic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (wantBubble) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        createChannel()
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(ready = wait), type)

        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val proj = mpm.getMediaProjection(code, data) ?: error("no screen capture permission")
            projection = proj
            // Android 14+ requires a callback before capturing; it also fires when the user stops sharing.
            proj.registerCallback(object : MediaProjection.Callback() {
                // A late call from an older screen share must not end a new one.
                override fun onStop() { main.post { if (projection === proj) on(Event.SHARE_ENDED) } }
            }, main)
            if (wait) getReady()
        } catch (e: Exception) {
            startFailed(e)
            return
        }
        if (!wait) record(event)
    }

    private fun getReady() {
        if (wantBubble) showBubble()
        // After the bubble, so the button is on top if they overlap. Posted, so the touch is over before the window goes.
        button = RecordButton(this) { main.post { on(Event.TAP) } }.also { it.show() }
        if (Build.VERSION.SDK_INT >= 34) main.postDelayed(expire, READY_LIMIT_MS)
        phase = Phase.READY
        RecState.set(this, ready = true)
        Log.i(Recorder.TAG, "ready: waiting for a tap, nothing is recorded")
    }

    private fun showBubble() {
        bubble = Bubble(this, this).also { runCatching { it.show() } }
    }

    /** Pause and Stop that the video does not show. Where it cannot be shown, the pull-down menu is the only way. */
    private fun showBar() {
        if (!ControlBar.canShow(this)) {
            Log.i(Recorder.TAG, "no bar: Android version (API ${Build.VERSION.SDK_INT}), not allowed to float, or a screen reader is on")
            return
        }
        // Stop is posted, so the touch is over before the window goes.
        val b = ControlBar(this, onPause = { togglePause(fromBar = true) }, onStop = { main.post { on(Event.BAR_STOP) } })
        runCatching { b.show(bubble?.bounds()) }
            .onSuccess { bar = b }
            .onFailure { Log.e(Recorder.TAG, "bar could not be shown", it); b.hide() }
    }

    private fun startFailed(e: Exception) {
        Log.e(Recorder.TAG, "could not start recording", e)
        toast(getString(R.string.start_failed, e.message ?: e.javaClass.simpleName))
        reset()
    }

    /** Back to idle without a video, from ready or from a failed start: takes everything away again. */
    private fun reset() {
        phase = Phase.IDLE
        hideWindows()
        cleanup(finished = false)
        RecState.set(this, ready = false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun hideButton() {
        main.removeCallbacks(expire)
        button?.hide()
        button = null
    }

    private fun hideWindows() {
        hideButton()
        bar?.hide()
        bar = null
        bubble?.hide()
        bubble = null
    }

    private fun storageFull() = runCatching { RecordRules.storageFull(FullVersions.freeBytes()) }
        .onFailure { Log.w(Recorder.TAG, "free space not known", it) }.getOrDefault(false)

    private fun record(event: Event) {
        if (storageFull()) {
            toast(getString(R.string.storage_full))
            reset()
            return
        }
        // The button must never be in the video: its window is removed before any capture exists, and a frame that
        // still shows it falls in the start that the recorder drops (RecordRules.startSkipUs).
        hideButton()
        var rec: Recorder? = null
        try {
            val proj = projection ?: error("no screen capture permission")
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
            val id = ContentUris.parseId(u)
            MediaStoreRecordings.writing = id
            MediaStoreRecordings(this).remember(id) // already now: the app can die at any moment after this
            val fd = contentResolver.openFileDescriptor(u, "rw") ?: error("could not open the video file")
            pfd = fd

            val (w, h) = Screen.size(this)
            wantStartCut = Prefs.startCut(this)
            val r = Recorder(
                proj, w, h, Screen.dpi(this), wantPhone, wantMic, Prefs.videoQuality(this), fd.fileDescriptor, wantStartCut,
            )
            rec = r
            r.start(RecordRules.startSkipUs(event, ShadeWatcher.connected))
            recorder = r
            if (wantPhone && !r.hasPhoneSound) toast(getString(R.string.no_phone_sound))
        } catch (e: Exception) {
            runCatching { rec?.stop() } // frees encoders, sound inputs and threads from a half-done start
            startFailed(e)
            return
        }

        if (wantBubble && bubble == null) showBubble()
        phase = Phase.RECORDING
        hidden = false
        main.removeCallbacks(watchStorage)
        main.postDelayed(watchStorage, STORAGE_CHECK_MS)
        RecState.addListener(stateListener)
        RecState.set(this, recording = true, paused = false)
        showBar() // after the bubble, so it is on top if they overlap
    }

    private fun togglePause(fromBar: Boolean) {
        if (recorder == null) return
        RecState.set(this, paused = !RecState.paused)
        Log.i(Recorder.TAG, "${if (RecState.paused) "pause" else "resume"} from the ${if (fromBar) "bar" else "menu"}")
        applyHidden(fromBar) // now, not from the listener, which does not know who asked
    }

    /** Cuts the video while paused or while the pull-down menu is open. */
    private fun applyHidden(fromBar: Boolean = false) {
        val rec = recorder ?: return
        val want = RecState.paused || RecState.shadeOpen || RecState.appOpen
        if (want == hidden) return
        hidden = want
        val watched = ShadeWatcher.connected
        val tailUs = RecordRules.tailUs(fromBar, watched)
        rec.setHidden(want, RecordRules.rewindUs(fromBar, watched), tailUs)
        // A little after the cut ends and the recorder has asked for a key frame.
        if (!want) main.postDelayed({ bar?.refreshVideo() }, tailUs / 1000 + 20)
    }

    private fun stopRecording(event: Event) {
        val rec = recorder ?: return
        val fromBar = event == Event.BAR_STOP
        val full = event == Event.STORAGE_FULL
        Log.i(Recorder.TAG, if (fromBar) "stop from the bar" else "stop")
        phase = Phase.STOPPING
        recorder = null
        RecState.removeListener(stateListener)
        // Cut the last moment (reaching for the stop button) unless it is already being cut.
        if (!hidden) rec.setHidden(true, RecordRules.rewindUs(fromBar, ShadeWatcher.connected), 0)
        hideWindows()
        Thread({
            val ok = runCatching { rec.stop() }.onFailure { Log.e(Recorder.TAG, "stop failed", it) }.getOrDefault(false)
            main.post {
                val video = uri
                val place = cleanup(finished = ok)
                // Without ok the file had an error. It plays, but nothing of it may go to the trash.
                if (ok && place == Place.VISIBLE && video != null && !full && wantStartCut && Prefs.startCut(this)) cutStart(video)
                else finished(getString(when (place) {
                    Place.PENDING -> R.string.saved_hidden
                    Place.VISIBLE -> if (full) R.string.saved_storage_full else R.string.saved
                    else -> R.string.nothing_saved
                }))
            }
        }, "nocturne-stop").start()
    }

    /** The full video is saved by now. The service stays in front, so Android lets the cut finish. */
    private fun cutStart(video: Uri) {
        RecState.set(this, recording = false, paused = false, cutting = true)
        // Not startForeground again: Android would check anew whether this app may start it now.
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, cuttingNotification()) }
        toast(getString(R.string.saved_cutting)) // the cut can take a while, and nothing else pops up until then
        // With the screen off the phone may sleep, also with a service in front, and the cut would stand still.
        val awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nocturne:cut")
        awake.setReferenceCounted(false) // released twice when the time is over
        Thread({
            awake.acquire(AWAKE_LIMIT_MS)
            val o = runCatching { FullVersions.cut(this, video) }.onFailure { Log.e(Recorder.TAG, "start cut failed", it) }
                .getOrDefault(FullVersions.Outcome(FullVersions.Result.FAILED))
            awake.release()
            Log.i(Recorder.TAG, "start cut: ${o.result}, ${o.cutMs} ms")
            val msg = when (o.result) {
                FullVersions.Result.CUT -> getString(R.string.saved_cut, RecordingFormat.seconds(o.cutMs))
                FullVersions.Result.NOTHING_FOUND, FullVersions.Result.LATER -> getString(R.string.saved)
                FullVersions.Result.NO_SPACE -> getString(R.string.saved_no_space)
                FullVersions.Result.FAILED -> getString(R.string.saved_not_cut)
                FullVersions.Result.DELETED -> null
            }
            main.post { finished(msg) }
        }, "nocturne-cut").start()
    }

    /** Only now is a new recording allowed to start. */
    private fun finished(msg: String?) {
        RecState.set(this, recording = false, paused = false, cutting = false)
        if (msg != null) toast(msg)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        phase = Phase.IDLE
        stopSelf()
    }

    /** Returns where the video is now, see [RecordingKeeper.end]. */
    private fun cleanup(finished: Boolean): Place {
        runCatching { projection?.stop() }
        projection = null
        runCatching { pfd?.close() }
        pfd = null
        val place = uri?.let { RecordingKeeper(MediaStoreRecordings(this)).end(ContentUris.parseId(it), finished) }
        uri = null
        MediaStoreRecordings.writing = 0
        return place ?: Place.MISSING
    }

    override fun onDestroy() {
        RecState.removeListener(stateListener)
        if (phase == Phase.READY) reset()
        recorder?.let { rec ->
            // Killed mid-recording: try to keep what was recorded.
            recorder = null
            hideWindows()
            val ok = runCatching { rec.stop() }.getOrDefault(false)
            cleanup(finished = ok)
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

    private fun notification(title: Int, text: Int): NotificationCompat.Builder {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile_rec)
            .setContentTitle(getString(title))
            .setContentText(getString(text))
            .setColor(ContextCompat.getColor(this, R.color.blood))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
    }

    private fun cuttingNotification() = notification(R.string.notif_cutting, R.string.notif_cutting_hint)
        .setStyle(NotificationCompat.BigTextStyle().bigText(getString(R.string.notif_cutting_hint)))
        .setProgress(0, 0, true)
        .build()

    private fun buildNotification(ready: Boolean = false): Notification {
        val paused = RecState.paused
        val b = notification(
            if (ready) R.string.notif_ready else if (paused) R.string.notif_paused else R.string.notif_recording,
            if (ready) R.string.notif_ready_hint else R.string.notif_hint,
        )
        if (ready) {
            b.setStyle(NotificationCompat.BigTextStyle().bigText(getString(R.string.notif_ready_hint)))
            b.addAction(R.drawable.ic_tile_rec, getString(R.string.tile_rec), pi(ACTION_RECORD, 3))
        } else {
            b.addAction(
                if (paused) R.drawable.ic_tile_rec else R.drawable.ic_tile_pause,
                getString(if (paused) R.string.resume else R.string.pause),
                pi(ACTION_TOGGLE_PAUSE, 1),
            )
        }
        return b.addAction(R.drawable.ic_stop, getString(if (ready) R.string.cancel else R.string.stop), pi(ACTION_STOP, 2)).build()
    }

    private fun updateNotification() {
        if (recorder == null) return
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification()) }
    }

    /** Takes the place of the one before, which would otherwise stay for seconds and say something old. */
    private fun toast(msg: String) = main.post {
        lastToast?.cancel()
        lastToast = Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).also { it.show() }
    }
}
