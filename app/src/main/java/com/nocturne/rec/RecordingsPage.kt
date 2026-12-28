package com.nocturne.rec

import android.app.Activity
import android.app.AlertDialog
import android.app.RecoverableSecurityException
import android.content.ClipData
import android.content.ContentUris
import android.content.Intent
import android.content.IntentSender
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.DateUtils
import android.util.Log
import android.util.LruCache
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/** The RECORDINGS tab: list, play, share, delete, undo a start cut. */
class RecordingsPage(private val activity: Activity, root: View) {
    private val list: ListView = root.findViewById(R.id.recordings_list)
    private val empty: View = root.findViewById(R.id.recordings_empty)
    private val adapter = Adapter()
    private var generation = 0 // drops the result of an older refresh that finishes after a newer one
    private var pendingDelete: Uri? = null // waiting for Android's own delete prompt

    init {
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            val rec = adapter.getItem(pos) ?: return@setOnItemClickListener
            activity.startActivity(Intent(activity, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_URI, rec.uri))
        }
    }

    fun refresh() {
        val gen = ++generation
        worker.execute {
            val found = runCatching { query() }.onFailure { Log.e(TAG, "could not list recordings", it) }.getOrDefault(emptyList())
            activity.runOnUiThread {
                if (gen != generation || activity.isDestroyed) return@runOnUiThread
                adapter.clear()
                adapter.addAll(found)
                // Only now: set earlier, "No recordings yet" flashes while the first query runs.
                if (list.emptyView == null) list.emptyView = empty
            }
        }
    }

    /** MainActivity forwards its onActivityResult here; returns true when the result was ours. */
    fun onActivityResult(requestCode: Int, resultCode: Int): Boolean {
        if (requestCode != REQ_DELETE) return false
        val uri = pendingDelete
        pendingDelete = null
        val ok = when (RecordingsQuery.afterDeletePrompt(Build.VERSION.SDK_INT, resultCode == Activity.RESULT_OK, uri != null)) {
            RecordingsQuery.AfterPrompt.DONE -> true
            RecordingsQuery.AfterPrompt.DELETE_NOW ->
                runCatching { activity.contentResolver.delete(uri!!, null, null) }.onFailure { Log.e(TAG, "delete failed", it) }.isSuccess
            RecordingsQuery.AfterPrompt.NOTHING -> false
        }
        if (ok) Toast.makeText(activity, R.string.deleted, Toast.LENGTH_SHORT).show()
        refresh()
        return true
    }

    /** Keeps the file waiting for Android's delete prompt across a recreate (Android 10 deletes it afterwards). */
    fun save(out: Bundle) {
        pendingDelete?.let { out.putParcelable(KEY_PENDING, it) }
    }

    fun restore(state: Bundle?) {
        @Suppress("DEPRECATION")
        pendingDelete = state?.getParcelable(KEY_PENDING)
    }

    private fun query(): List<Recording> {
        FullVersions.tidy(activity)
        val cuts = FullVersions.cuts(activity)
        val cols = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DATE_TAKEN,
            MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.DURATION, MediaStore.Video.Media.SIZE,
        )
        val out = ArrayList<Recording>()
        activity.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cols, RecordingsQuery.SELECTION, RecordingsQuery.ARGS, RecordingsQuery.SORT,
        )?.use { c ->
            while (c.moveToNext()) {
                val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
                var duration = c.getLong(4)
                if (duration <= 0) duration = readDuration(uri)
                val row = Row(Place.VISIBLE, c.getString(1) ?: "", c.getLong(5))
                val cut = cuts[c.getLong(0)]?.takeIf { CutRules.placeOfCut(it, row) == Place.VISIBLE }
                // The cut file was made a little later than the recording: show when that was.
                val taken = cut?.takenMs ?: RecordingsQuery.takenMs(c.getLong(2), c.getLong(3))
                out += Recording(uri, row.name, taken, duration, cut)
            }
        }
        return out
    }

    private fun readDuration(uri: Uri): Long = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(activity, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            r.release()
        }
    }.getOrDefault(0L)

    private fun share(rec: Recording) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, rec.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, rec.uri) // the chooser copies this and the read grant to the target app
        activity.startActivity(Intent.createChooser(send, activity.getString(R.string.share_with)))
    }

    @Suppress("DEPRECATION") // THEME_DEVICE_DEFAULT_DARK: a dark dialog without adding a style
    private fun confirmDelete(rec: Recording) {
        AlertDialog.Builder(activity, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle(R.string.delete_title)
            .setPositiveButton(R.string.delete_yes) { _, _ -> deleteChosen(rec.uri) }
            .setNegativeButton(R.string.delete_no, null)
            .show()
    }

    /** The question may have been open while the start of this video was cut. */
    private fun deleteChosen(chosen: Uri) = worker.execute {
        val uri = runCatching { FullVersions.toDelete(activity, chosen) }.onFailure { Log.e(TAG, "could not look up $chosen", it) }.getOrDefault(chosen)
        activity.runOnUiThread { delete(uri) }
    }

    private fun delete(uri: Uri) {
        try {
            activity.contentResolver.delete(uri, null, null)
            Toast.makeText(activity, R.string.deleted, Toast.LENGTH_SHORT).show()
            refresh()
        } catch (e: SecurityException) {
            // The file is not ours any more (e.g. after a reinstall): Android must ask the user itself.
            val sender = when (RecordingsQuery.deleteRoute(Build.VERSION.SDK_INT, e is RecoverableSecurityException)) {
                RecordingsQuery.DeleteRoute.REQUEST -> MediaStore.createDeleteRequest(activity.contentResolver, listOf(uri)).intentSender
                RecordingsQuery.DeleteRoute.RECOVER -> (e as RecoverableSecurityException).userAction.actionIntent.intentSender
                RecordingsQuery.DeleteRoute.FAIL -> {
                    Log.e(TAG, "delete refused", e)
                    return
                }
            }
            try {
                pendingDelete = uri
                activity.startIntentSenderForResult(sender, REQ_DELETE, null, 0, 0, 0)
            } catch (e2: IntentSender.SendIntentException) {
                pendingDelete = null
                Log.e(TAG, "could not ask to delete", e2)
            }
        }
    }

    private fun undoCut(cut: CutEntry, button: View) {
        button.isEnabled = false // until the list is drawn again
        worker.execute {
            val msg = when (FullVersions.undo(activity, cut.cutId)) {
                CutKeeper.Undo.DONE -> R.string.undo_done
                CutKeeper.Undo.BOTH_KEPT -> R.string.undo_both
                CutKeeper.Undo.TOO_LATE -> R.string.undo_too_late
                CutKeeper.Undo.FAILED -> R.string.undo_failed
                CutKeeper.Undo.NOTHING -> null // pressed twice
            }
            activity.runOnUiThread {
                if (msg != null) Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                refresh()
            }
        }
    }

    private fun showCut(row: View, cut: CutEntry?) {
        row.findViewById<View>(R.id.rec_cut_box).visibility = if (cut == null) View.GONE else View.VISIBLE
        if (cut == null) return
        val canUndo = cut.state != CutState.GONE
        row.findViewById<TextView>(R.id.rec_cut).text =
            activity.getString(if (canUndo) R.string.row_cut else R.string.row_cut_final, RecordingFormat.seconds(cut.cutMs))
        val button = row.findViewById<View>(R.id.rec_undo)
        button.visibility = if (canUndo) View.VISIBLE else View.GONE
        button.isEnabled = true
        button.setOnClickListener { undoCut(cut, button) }
    }

    private fun loadThumb(view: ImageView, uri: Uri) {
        view.tag = uri
        val cached = thumbs.get(uri)
        view.setImageBitmap(cached)
        if (cached != null) return
        val w = view.layoutParams.width // px; fixed in item_recording.xml
        val h = view.layoutParams.height
        worker.execute {
            // loadThumbnail shrinks to fit *inside* the asked size, so a tall video asked at 320x180 came back 80x180
            // and was stretched 3x (blurry). Ask big, then crop to the view's exact pixels.
            val bmp = runCatching {
                val src = activity.contentResolver.loadThumbnail(uri, Size(THUMB_ASK, THUMB_ASK), null)
                ThumbnailUtils.extractThumbnail(src, w, h, ThumbnailUtils.OPTIONS_RECYCLE_INPUT)
            }.getOrNull() ?: return@execute
            thumbs.put(uri, bmp)
            activity.runOnUiThread {
                // The row may show another recording by now (ListView reuses rows).
                if (!activity.isDestroyed && view.tag == uri) view.setImageBitmap(bmp)
            }
        }
    }

    private inner class Adapter : ArrayAdapter<Recording>(activity, 0) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: activity.layoutInflater.inflate(R.layout.item_recording, parent, false)
            val rec = getItem(position)!!
            v.findViewById<TextView>(R.id.rec_when).text = DateUtils.formatDateTime(
                activity, rec.takenMs,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
            )
            v.findViewById<TextView>(R.id.rec_length).text = RecordingFormat.duration(rec.durationMs)
            showCut(v, rec.cut)
            loadThumb(v.findViewById(R.id.rec_thumb), rec.uri)
            v.findViewById<View>(R.id.rec_share).setOnClickListener { share(rec) }
            v.findViewById<View>(R.id.rec_delete).setOnClickListener { confirmDelete(rec) }
            return v
        }
    }

    companion object {
        private const val TAG = "Nocturne"
        const val REQ_DELETE = 4101
        private const val KEY_PENDING = "pendingDelete"
        private const val THUMB_ASK = 1024 // MediaStore's own video thumbnails can be smaller (e.g. 540 px long side)

        // Shared by all page instances, so a recreated Activity does not leave idle threads behind.
        private val worker = Executors.newFixedThreadPool(2)

        // shortcut: about 8 MB of row-sized thumbnails (~140 KB each) for the whole app; enough for a personal list.
        private val thumbs = object : LruCache<Uri, Bitmap>(8 * 1024 * 1024) {
            override fun sizeOf(key: Uri, value: Bitmap) = value.byteCount
        }
    }
}
