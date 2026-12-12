package com.nocturne.rec

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick-settings tile: tap to start recording, tap again to stop. */
class RecTile : TileService() {
    override fun onStartListening() {
        val t = qsTile ?: return
        t.state = if (RecState.recording) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = getString(if (RecState.recording) R.string.stop else R.string.tile_rec)
        t.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        if (RecState.recording) {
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
class PauseTile : TileService() {
    override fun onStartListening() {
        val t = qsTile ?: return
        t.state = when {
            !RecState.recording -> Tile.STATE_UNAVAILABLE
            RecState.paused -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        t.label = getString(if (RecState.paused) R.string.resume else R.string.pause)
        t.updateTile()
    }

    override fun onClick() {
        if (RecState.recording) startService(RecorderService.intent(this, RecorderService.ACTION_TOGGLE_PAUSE))
    }
}
