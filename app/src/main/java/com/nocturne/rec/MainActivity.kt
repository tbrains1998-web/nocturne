package com.nocturne.rec

import android.app.Activity
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var record: Button
    private lateinit var watcherStatus: TextView
    private lateinit var watcherButton: Button
    private lateinit var overlayStatus: TextView
    private lateinit var overlayButton: Button
    private lateinit var barHint: TextView
    private lateinit var pageRecord: View
    private lateinit var pageRecordings: View
    private lateinit var tabRecord: Button
    private lateinit var tabRecordings: Button
    private lateinit var recordingsPage: RecordingsPage
    private var showingRecordings = false
    private var wasRecording = false
    private var wasCutting = false
    private val listener: () -> Unit = {
        refresh()
        if (RecordingsQuery.refreshOnStateChange(wasRecording, RecState.recording, showingRecordings) ||
            RecordingsQuery.refreshOnStateChange(wasCutting, RecState.cutting, showingRecordings)
        ) recordingsPage.refresh()
        wasRecording = RecState.recording
        wasCutting = RecState.cutting
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        record = findViewById(R.id.record)
        watcherStatus = findViewById(R.id.watcher_status)
        watcherButton = findViewById(R.id.watcher_button)
        overlayStatus = findViewById(R.id.overlay_status)
        overlayButton = findViewById(R.id.overlay_button)
        barHint = findViewById(R.id.bar_hint)
        pageRecord = findViewById(R.id.page_record)
        pageRecordings = findViewById(R.id.page_recordings)
        tabRecord = findViewById(R.id.tab_record)
        tabRecordings = findViewById(R.id.tab_recordings)

        BubbleSizeCard(this, pageRecord)
        QualityCard(this, pageRecord)
        recordingsPage = RecordingsPage(this, pageRecordings)
        recordingsPage.restore(savedInstanceState)
        tabRecord.setOnClickListener { showTab(false) }
        tabRecordings.setOnClickListener { showTab(true) }
        showTab(savedInstanceState?.getBoolean("tab") ?: false)

        bindSwitch(R.id.sw_phone, "phoneSound", Prefs.phoneSound(this))
        bindSwitch(R.id.sw_mic, "mic", Prefs.mic(this))
        bindSwitch(R.id.sw_bubble, "bubble", Prefs.bubble(this))
        bindSwitch(R.id.sw_bubble_pause, "bubblePausesClip", Prefs.bubblePausesClip(this))
        bindSwitch(R.id.sw_start_cut, "startCut", Prefs.startCut(this))
        if (!FullVersions.supported) findViewById<View>(R.id.start_cut_box).visibility = View.GONE

        record.setOnClickListener {
            if (RecState.cutting) {
                Toast.makeText(this, R.string.cutting_wait, Toast.LENGTH_SHORT).show()
            } else if (RecState.active) {
                startService(RecorderService.intent(this, RecorderService.ACTION_STOP))
            } else {
                startActivity(Intent(this, StartActivity::class.java).putExtra(StartActivity.EXTRA_GO_HOME, true))
            }
        }
        watcherButton.setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        overlayButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }

        val tiles = findViewById<Button>(R.id.tiles_button)
        if (Build.VERSION.SDK_INT >= 33) {
            tiles.setOnClickListener { addTiles() }
        } else {
            tiles.visibility = View.GONE
            findViewById<TextView>(R.id.tiles_hint).setText(R.string.tiles_hint_manual)
        }
    }

    override fun onResume() {
        super.onResume()
        wasRecording = RecState.recording
        wasCutting = RecState.cutting
        RecState.addListener(listener)
        RecState.setAppOpen(this, true)
        refresh()
        recordingsPage.refresh() // also when hidden: it goes on with a cut that a killed app left, see FullVersions.tidy
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("tab", showingRecordings)
        recordingsPage.save(outState)
    }

    @Deprecated("Activity API; Android's delete prompt answers here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (!recordingsPage.onActivityResult(requestCode, resultCode)) super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onPause() {
        RecState.setAppOpen(this, false)
        RecState.removeListener(listener)
        super.onPause()
    }

    private fun showTab(recordings: Boolean) {
        showingRecordings = recordings
        tabRecord.isActivated = !recordings
        tabRecordings.isActivated = recordings
        tabRecord.isSelected = !recordings // TalkBack reads "selected" for the active tab
        tabRecordings.isSelected = recordings
        pageRecord.visibility = if (recordings) View.GONE else View.VISIBLE
        pageRecordings.visibility = if (recordings) View.VISIBLE else View.GONE
        if (recordings) recordingsPage.refresh()
    }

    private fun bindSwitch(id: Int, key: String, value: Boolean) {
        val s = findViewById<Switch>(id)
        s.isChecked = value
        s.setOnCheckedChangeListener { _, on -> Prefs.set(this, key, on) }
    }

    private fun refresh() {
        record.setText(
            if (RecState.recording) R.string.end
            else if (RecState.ready) R.string.cancel_big
            else if (RecState.cutting) R.string.cutting_big
            else R.string.begin,
        )
        record.isActivated = RecState.active

        val watching = ShadeWatcher.connected
        watcherStatus.setText(if (watching) R.string.watcher_on else R.string.watcher_off)
        watcherButton.visibility = if (watching) View.GONE else View.VISIBLE

        val overlay = Settings.canDrawOverlays(this)
        overlayStatus.setText(if (overlay) R.string.overlay_on else R.string.overlay_off)
        overlayButton.visibility = if (overlay) View.GONE else View.VISIBLE
        barHint.setText(if (overlay) R.string.bar_on else R.string.bar_off)
        // Not a word about the bar on phones that do not get it.
        barHint.visibility = if (ControlBar.canShow(this, canFloat = true)) View.VISIBLE else View.GONE
    }

    private fun addTiles() {
        if (Build.VERSION.SDK_INT < 33) return
        val sbm = getSystemService(StatusBarManager::class.java)
        val icon = { res: Int -> Icon.createWithResource(this, res) }
        // Android shows one "add tile?" prompt at a time, so ask for the second after the first is answered.
        sbm.requestAddTileService(
            ComponentName(this, RecTile::class.java), getString(R.string.tile_rec), icon(R.drawable.ic_tile_rec), mainExecutor,
        ) {
            sbm.requestAddTileService(
                ComponentName(this, PauseTile::class.java), getString(R.string.tile_pause), icon(R.drawable.ic_tile_pause),
                mainExecutor,
            ) { Toast.makeText(this, R.string.tiles_done, Toast.LENGTH_SHORT).show() }
        }
    }
}
