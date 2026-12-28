package com.nocturne.rec

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.MediaStore.Video.Media
import android.provider.Settings
import android.util.Log
import androidx.annotation.ChecksSdkIntAtLeast

/**
 * Cuts the start of a new recording and keeps the full version for 24 hours, so the cut can be undone.
 *
 * The full version waits in Android's trash. Android deletes it there only after 30 days, so [FullVersionsJob] and
 * every look at the recordings do it earlier. Only videos on the list saved here are ever deleted.
 * Everything here is slow: never call it on the main thread. [CutKeeper] has the steps.
 */
object FullVersions {
    /** LATER: the cut is finished, but Android did not let it be shown or removed now. The app tries again when it opens. */
    enum class Result { CUT, NOTHING_FOUND, NO_SPACE, FAILED, DELETED, LATER }
    class Outcome(val result: Result, val cutMs: Long = 0)

    private const val TAG = "Nocturne"
    private const val JOB_ID = 1

    /** The start cut needs Android's trash, which apps may use from Android 11 on. */
    @get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.R)
    val supported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** True while [cut] works on a video that is not finished yet. */
    @Volatile private var cutting = false

    /** Free space where the videos are. */
    fun freeBytes(): Long = StatFs(Environment.getExternalStorageDirectory().path).availableBytes

    /** Cuts the start of [video], a finished recording. If anything goes wrong, the full video stays as it was. */
    fun cut(ctx: Context, video: Uri): Outcome {
        if (!supported) return Outcome(Result.NOTHING_FOUND)
        val store = MediaStoreCuts(ctx.applicationContext)
        var cutId = 0L
        var cutMs = 0L
        cutting = true
        try {
            val fullId = ContentUris.parseId(video)
            val full = store.look(fullId)
            check(full != null && full.place == Place.VISIBLE && full.size > 0) { "the full video is not ready: $full" }
            val cutUs = StartCutter.find(ctx, video)?.takeIf { it > 0 } ?: return Outcome(Result.NOTHING_FOUND)
            cutMs = cutUs / 1000
            val free = freeBytes()
            if (!CutRules.enoughSpace(free, full.size)) {
                Log.w(TAG, "no start cut: $free bytes free, the video has ${full.size}")
                return Outcome(Result.NO_SPACE)
            }

            val out = store.insert(CutRules.cutName(full.name))
            cutId = ContentUris.parseId(out)
            val e = try {
                val name = store.look(cutId)?.name ?: error("could not read the new video back")
                CutEntry(CutState.WRITING, cutId, fullId, cutMs, full.takenMs, name, full.name, full.size).also(store::save)
            } catch (e: Exception) {
                store.delete(cutId, Place.PENDING) // not on the list, so nothing else would remove it
                throw e
            }
            ctx.contentResolver.openFileDescriptor(out, "rw").use { fd ->
                checkNotNull(fd) { "could not open the new video" }
                StartCutter.write(ctx, video, cutUs, fd.fileDescriptor)
                fd.fileDescriptor.sync()
            }
            check(StartCutter.verify(ctx, video, out, cutUs)) { "the cut video is not right" }
            store.save(e.copy(state = CutState.READY))
        } catch (e: Exception) {
            Log.e(TAG, "start cut failed, the full video stays", e)
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "start cut failed, the full video stays", e)
        } finally {
            cutting = false
            tidy(ctx) // shows the cut video and puts the full one away, or removes what is half made
        }
        synchronized(this) {
            runCatching { CutKeeper(store).dropIfNotShown(cutId) }.onFailure { Log.e(TAG, "start cut $cutId could not be removed", it) }
        }
        val e = store.entries().find { it.cutId == cutId }
        val fullPlace = runCatching { store.look(ContentUris.parseId(video))?.place }.getOrNull()
        val cutPlace = e?.let { store.look(cutId)?.let { row -> CutRules.placeOfCut(e, row) } }
        return Outcome(CutRules.result(e?.state, fullPlace, cutPlace), cutMs)
    }

    /** Goes on where a killed app stopped, also with a recording that is still hidden, and deletes full versions after their 24 hours. */
    @Synchronized
    fun tidy(ctx: Context) {
        runCatching { RecordingKeeper(MediaStoreRecordings(ctx)).showLeft() }
            .onFailure { Log.e(TAG, "hidden recordings not looked at", it) }
        if (!supported) return
        val app = ctx.applicationContext
        val store = MediaStoreCuts(app)
        val keeper = CutKeeper(store)
        for (e in store.entries()) {
            if (!CutRules.mayTouch(e.state, cutting)) continue
            runCatching { keeper.settle(e) }.onFailure { Log.e(TAG, "start cut ${e.cutId} stays at ${e.state}", it) }
        }
        runCatching { schedule(app, CutRules.nextCheckMs(store.entries(), store.elapsedMs())) }
            .onFailure { Log.e(TAG, "no clean up job", it) }
    }

    @Synchronized
    fun undo(ctx: Context, cutId: Long): CutKeeper.Undo {
        if (!supported) return CutKeeper.Undo.NOTHING
        val result = runCatching { CutKeeper(MediaStoreCuts(ctx.applicationContext)).undo(cutId) }
            .onFailure { Log.e(TAG, "undo failed", it) }.getOrDefault(CutKeeper.Undo.FAILED)
        Log.i(TAG, "undo cut $cutId: $result")
        return result
    }

    /** The video to delete when the user chose [video], see [CutKeeper.toDelete]. */
    @Synchronized
    fun toDelete(ctx: Context, video: Uri): Uri {
        if (!supported) return video
        val id = ContentUris.parseId(video)
        val now = CutKeeper(MediaStoreCuts(ctx.applicationContext)).toDelete(id)
        return if (now == id) video else ContentUris.withAppendedId(Media.EXTERNAL_CONTENT_URI, now)
    }

    /** The cut videos by their id, to show in the list. */
    fun cuts(ctx: Context): Map<Long, CutEntry> =
        if (supported) MediaStoreCuts(ctx.applicationContext).entries().associateBy { it.cutId } else emptyMap()

    private fun schedule(app: Context, inMs: Long?) {
        val jobs = app.getSystemService(JobScheduler::class.java)
        if (inMs == null) {
            jobs.cancel(JOB_ID)
            return
        }
        jobs.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(app, FullVersionsJob::class.java)).setMinimumLatency(inMs).setPersisted(true).build(),
        )
    }
}

/** Deletes full versions after 24 hours when the app is not opened. Android may run it later than that. */
class FullVersionsJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread({
            FullVersions.tidy(this)
            jobFinished(params, false)
        }, "nocturne-tidy").start()
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}

/** True if [video] opens and has a first picture. A file without its index, from an app that was killed, does not. */
internal fun videoOpens(ctx: Context, video: Uri): Boolean = runCatching {
    val x = MediaExtractor()
    try {
        x.setDataSource(ctx, video, null)
        val track = (0 until x.trackCount).first { x.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
        x.selectTrack(track)
        x.sampleSize > 0
    } finally {
        x.release()
    }
}.onFailure { Log.e(Recorder.TAG, "$video does not open", it) }.getOrDefault(false)

/** The list of cuts on disk, and the videos in Android's media store. Rows are found by their id only. Android 11+. */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
private class MediaStoreCuts(private val app: Context) : CutStore {
    private val resolver = app.contentResolver
    private val list = app.getSharedPreferences("cuts", Context.MODE_PRIVATE)
    private val videos = Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    private fun uri(id: Long) = ContentUris.withAppendedId(videos, id)

    fun insert(name: String): Uri = resolver.insert(
        videos,
        ContentValues().apply {
            put(Media.DISPLAY_NAME, name)
            put(Media.MIME_TYPE, "video/mp4")
            put(Media.RELATIVE_PATH, "Movies/Nocturne")
            put(Media.IS_PENDING, 1)
        },
    ) ?: error("could not create the cut video")

    override fun look(id: Long): Row? = runCatching {
        val cols = arrayOf(Media.IS_PENDING, Media.IS_TRASHED, Media.DISPLAY_NAME, Media.SIZE, Media.DATE_TAKEN, Media.DATE_ADDED)
        val all = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        resolver.query(uri(id), cols, all, null)?.use { c ->
            if (!c.moveToFirst()) return@use Row(Place.MISSING)
            val place = if (c.getInt(0) != 0) Place.PENDING else if (c.getInt(1) != 0) Place.TRASHED else Place.VISIBLE
            Row(place, c.getString(2) ?: "", c.getLong(3), RecordingsQuery.takenMs(c.getLong(4), c.getLong(5)), c.getLong(5))
        }
    }.onFailure { log("could not look up video $id", it) }.getOrNull()

    override fun publish(e: CutEntry) {
        val full = look(e.fullId)
        update(e.cutId, ContentValues().apply {
            put(Media.IS_PENDING, 0)
            // The list is sorted by this. Android takes it only in the step that makes a video visible.
            if (full != null && full.addedSec > 0) put(Media.DATE_ADDED, full.addedSec)
        })
    }

    override fun setTrashed(id: Long, trashed: Boolean) = update(id, ContentValues().apply { put(Media.IS_TRASHED, if (trashed) 1 else 0) })

    private fun update(id: Long, values: ContentValues) {
        val n = resolver.update(uri(id), values, null)
        log("video $id: $values, $n changed")
    }

    override fun delete(id: Long, place: Place) {
        val pending = if (place == Place.PENDING) 1 else 0
        val trashed = if (place == Place.TRASHED) 1 else 0
        val still = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${Media.IS_PENDING} = $pending AND ${Media.IS_TRASHED} = $trashed")
        }
        log("video $id: ${resolver.delete(uri(id), still)} deleted ($place)")
    }

    override fun opens(id: Long) = videoOpens(app, uri(id))

    override fun entries(): List<CutEntry> = list.all.values.mapNotNull { v ->
        CutEntry.decode(v.toString()).also { if (it == null) Log.e(TAG, "damaged start cut entry left alone") }
    }

    override fun save(e: CutEntry) {
        val key = e.cutId.toString()
        val before = list.getString(key, null)
        if (list.edit().putString(key, e.encode()).commit()) return
        list.edit().putString(key, before).apply() // what is in memory must not be ahead of the disk
        error("could not save the list")
    }

    override fun forget(e: CutEntry) { list.edit().remove(e.cutId.toString()).commit() }

    override fun elapsedMs() = SystemClock.elapsedRealtime()
    override fun boot() = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
    override fun log(msg: String, e: Throwable?) { if (e == null) Log.i(TAG, msg) else Log.e(TAG, msg, e) }

    private companion object { const val TAG = "Nocturne" }
}
