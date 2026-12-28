package com.nocturne.rec

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.Video.Media
import android.util.Log

/** What [RecordingKeeper] needs from Android. Every change may throw. */
interface RecordingStore {
    /** The recordings that nobody could see yet, as far as known. */
    fun ids(): List<Long>
    /** True while recording [id] is being made. Asked after [ids], so a recording that begins meanwhile is not missed. */
    fun isWriting(id: Long): Boolean
    fun remember(id: Long)
    fun forget(id: Long)
    /** Null when Android gives no answer. */
    fun look(id: Long): Place?
    fun opens(id: Long): Boolean
    fun publish(id: Long)
    fun delete(id: Long)
    fun log(msg: String, e: Throwable? = null)
}

/**
 * Makes a recording visible when it ends. Until then only this app can see it, and Android deletes it after 7 days. So it
 * is on a list from its first moment on, and what a killed app or a refusal left hidden is shown the next time.
 */
class RecordingKeeper(private val store: RecordingStore) {
    /**
     * [finished]: the recorder reported no error. With an error the file can still be complete, so only one that does not
     * play is deleted. PENDING: not visible yet, [showLeft] tries again.
     */
    fun end(id: Long, finished: Boolean): Place {
        if (finished || store.opens(id)) return show(id)
        try {
            store.delete(id)
            store.forget(id)
        } catch (e: Exception) {
            store.log("recording $id could not be deleted", e)
        }
        return Place.MISSING
    }

    /** Shows what is complete but still hidden. Deletes nothing. */
    fun showLeft() {
        for (id in store.ids()) {
            if (store.isWriting(id)) continue
            when (store.look(id)) {
                null -> Unit
                Place.PENDING -> if (store.opens(id)) show(id) else store.log("recording $id was not finished, it does not play")
                else -> store.forget(id)
            }
        }
    }

    private fun show(id: Long): Place {
        try {
            store.publish(id)
        } catch (e: Exception) {
            store.log("recording $id could not be shown", e)
        }
        val now = store.look(id) ?: Place.PENDING
        store.log("recording $id: $now")
        if (now != Place.PENDING) store.forget(id)
        return now
    }
}

/** The list on disk, and the recordings in Android's media store. */
class MediaStoreRecordings(ctx: Context) : RecordingStore {
    companion object {
        /** The recording that is being made now, or 0. */
        @Volatile var writing = 0L
    }

    private val app = ctx.applicationContext
    private val resolver = app.contentResolver
    private val list = app.getSharedPreferences("hidden_recordings", Context.MODE_PRIVATE)

    private fun uri(id: Long): Uri = ContentUris.withAppendedId(Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), id)

    override fun ids() = list.all.keys.mapNotNull { it.toLongOrNull() }

    override fun isWriting(id: Long) = id == writing

    override fun remember(id: Long) {
        if (!list.edit().putBoolean(id.toString(), true).commit()) log("recording $id is not on the list on disk")
    }

    override fun forget(id: Long) { list.edit().remove(id.toString()).commit() }

    // Asked by its id, Android also gives a hidden video (MediaProvider, VIDEO_MEDIA_ID, Android 10 to 17).
    override fun look(id: Long): Place? = runCatching {
        resolver.query(uri(id), arrayOf(Media.IS_PENDING), null, null, null)?.use { c ->
            if (!c.moveToFirst()) Place.MISSING else if (c.getInt(0) != 0) Place.PENDING else Place.VISIBLE
        }
    }.onFailure { log("could not look up recording $id", it) }.getOrNull()

    override fun opens(id: Long) = videoOpens(app, uri(id))

    override fun publish(id: Long) {
        resolver.update(uri(id), ContentValues().apply { put(Media.IS_PENDING, 0) }, null, null)
    }

    override fun delete(id: Long) { resolver.delete(uri(id), null, null) }

    override fun log(msg: String, e: Throwable?) { if (e == null) Log.i(Recorder.TAG, msg) else Log.e(Recorder.TAG, msg, e) }
}
