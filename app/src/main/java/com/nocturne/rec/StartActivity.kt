package com.nocturne.rec

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.ContextCompat

/**
 * Invisible screen used to start a recording (from the app or the tile): asks for the runtime permissions the
 * chosen options need, then for Android's screen-capture consent, then hands the result to [RecorderService].
 */
class StartActivity : Activity() {
    companion object {
        private const val REQ_PERMS = 1
        private const val REQ_CAPTURE = 2
        const val EXTRA_GO_HOME = "goHome"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // consent dialog still on its way back
        if (RecState.active) {
            if (RecState.cutting) Toast.makeText(this, R.string.cutting_wait, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val missing = neededPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) askCapture() else requestPermissions(missing.toTypedArray(), REQ_PERMS)
    }

    private fun neededPermissions(): List<String> = buildList {
        if (Prefs.mic(this@StartActivity) || Prefs.phoneSound(this@StartActivity)) add(Manifest.permission.RECORD_AUDIO)
        if (Prefs.bubble(this@StartActivity)) add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) askCapture() // missing ones just turn that feature off for this recording
    }

    @Suppress("DEPRECATION")
    private fun askCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // Android 14+ also offers "share one app"; ask for the whole screen so the face bubble is in the video.
        val i = if (Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        startActivityForResult(i, REQ_CAPTURE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) {
            val fromApp = intent.getBooleanExtra(EXTRA_GO_HOME, false)
            val i = RecorderService.intent(this, RecorderService.ACTION_START)
                .putExtra(RecorderService.EXTRA_WAIT, fromApp) // the tile is used inside the other app: record at once
                .putExtra(RecorderService.EXTRA_CODE, resultCode)
                .putExtra(RecorderService.EXTRA_DATA, data)
            ContextCompat.startForegroundService(this, i)
            // Started from the app's own screen: go to the home screen so the video doesn't open on this app.
            if (fromApp) {
                startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } else {
            Toast.makeText(this, R.string.capture_denied, Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
