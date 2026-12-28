package com.nocturne.rec

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** A tile that is drawn again on every change while the menu is open. By itself Android asks only when the menu opens. */
abstract class StateTile : TileService() {
    private val listener: () -> Unit = { qsTile?.let { draw(it); it.updateTile() } }

    protected abstract fun draw(t: Tile)

    override fun onStartListening() {
        RecState.addListener(listener)
        listener()
    }

    override fun onStopListening() = RecState.removeListener(listener)

    override fun onDestroy() {
        RecState.removeListener(listener)
        super.onDestroy()
    }
}

/** Quick-settings tile: tap to start recording, tap again to stop. While the record button waits, a tap cancels. */
class RecTile : StateTile() {
    override fun draw(t: Tile) {
        t.state = if (RecState.cutting) Tile.STATE_UNAVAILABLE else if (RecState.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = getString(
            if (RecState.cutting) R.string.tile_cutting
            else if (RecState.recording) R.string.stop
            else if (RecState.ready) R.string.cancel
            else R.string.tile_rec,
        )
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        if (RecState.cutting) return
        if (RecState.active) {
            startService(RecorderService.intent(this, RecorderService.ACTION_STOP))
            return
        }
        val i = Intent(this, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(i)
        }
    }
}

/** Quick-settings tile: pause / resume the running recording. */
class PauseTile : StateTile() {
    override fun draw(t: Tile) {
        t.state = when {
            !RecState.recording -> Tile.STATE_UNAVAILABLE
            RecState.paused -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        t.label = getString(if (RecState.paused) R.string.resume else R.string.pause)
    }

    override fun onClick() {
        if (RecState.recording) startService(RecorderService.intent(this, RecorderService.ACTION_TOGGLE_PAUSE))
    }
}
