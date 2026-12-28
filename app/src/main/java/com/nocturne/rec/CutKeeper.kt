package com.nocturne.rec

/** Where a video is now. MISSING also means: that row is not the video we know any more, so it is not ours to touch. */
enum class Place { MISSING, PENDING, VISIBLE, TRASHED }

/** One video as Android lists it. */
data class Row(val place: Place, val name: String = "", val size: Long = 0, val takenMs: Long = 0, val addedSec: Long = 0)

/** How far the start cut of one recording is. Saved before the step it stands for, so a killed app can go on from it. */
enum class CutState {
    /** The cut video is being written. The full one was not touched. */
    WRITING,
    /** The cut video is complete and checked. Next: show it, put the full one in the trash. */
    READY,
    /** The full version is in the trash and its 24 hours run. */
    KEPT,
    /** "Undo cut" was pressed: the full version comes back, then the cut one goes. */
    UNDO,
    /** The full version is not kept any more. The entry only remembers how much was cut. */
    GONE,
}

/** [elapsedMs] and [boot]: when the 24 hours began, see [CutRules.waitFor]. [cutSize] is 0 until the cut video is visible. */
data class CutEntry(
    val state: CutState, val cutId: Long, val fullId: Long, val cutMs: Long, val takenMs: Long,
    val cutName: String, val fullName: String, val fullSize: Long,
    val cutSize: Long = 0, val elapsedMs: Long = 0, val boot: Int = 0,
) {
    // Android replaces line breaks in file names, so they can part the fields.
    fun encode() = listOf(state, cutId, fullId, cutMs, takenMs, cutName, fullName, fullSize, cutSize, elapsedMs, boot).joinToString("\n")

    companion object {
        /** Null when [s] is damaged: nothing is touched then. */
        fun decode(s: String): CutEntry? = runCatching {
            val f = s.split("\n")
            require(f.size == 11)
            CutEntry(
                CutState.valueOf(f[0]), f[1].toLong(), f[2].toLong(), f[3].toLong(), f[4].toLong(),
                f[5], f[6], f[7].toLong(), f[8].toLong(), f[9].toLong(), f[10].toInt(),
            )
        }.getOrNull()
    }
}

/** Plain rules for the full versions, kept free of Android objects so JVM tests can check them. */
object CutRules {
    const val KEEP_MS = 24 * 60 * 60 * 1000L
    /** Shortest wait before the clean up job runs again, also when a delete did not work. */
    const val RETRY_MS = 60 * 60 * 1000L
    /** Stays free after a cut, because the full version keeps its space for 24 hours: about 40 minutes of video on Medium. */
    private const val SPARE_BYTES = 2_000_000_000L

    enum class Step { NOTHING, FORGET, DROP_CUT, PUBLISH, TRASH, START_CLOCK, DELETE_FULL, BRING_BACK, FINISH_UNDO, GIVE_UP }

    enum class Wait { WAIT, DUE, OTHER_BOOT }

    /** The next step for a cut in [state], after a step or after the app was killed. */
    fun next(state: CutState, full: Place, cut: Place, wait: Wait): Step = when (state) {
        CutState.WRITING -> if (cut == Place.PENDING) Step.DROP_CUT else Step.FORGET
        CutState.READY -> when {
            cut == Place.PENDING -> if (full == Place.VISIBLE) Step.PUBLISH else Step.DROP_CUT // the user deleted the recording
            cut != Place.VISIBLE -> Step.FORGET
            full == Place.VISIBLE -> Step.TRASH
            full == Place.TRASHED -> Step.START_CLOCK
            else -> Step.GIVE_UP
        }
        CutState.KEPT -> when {
            full == Place.TRASHED -> when (wait) {
                Wait.WAIT -> Step.NOTHING
                Wait.DUE -> Step.DELETE_FULL
                Wait.OTHER_BOOT -> Step.START_CLOCK
            }
            // Deleted for good, or brought back by the user with another app: either way not ours any more.
            else -> Step.GIVE_UP
        }
        CutState.UNDO -> when {
            full == Place.TRASHED -> Step.BRING_BACK
            full != Place.VISIBLE -> Step.GIVE_UP
            cut == Place.VISIBLE -> Step.FINISH_UNDO
            else -> Step.FORGET
        }
        CutState.GONE -> if (cut == Place.MISSING) Step.FORGET else Step.NOTHING
    }

    /** The cut that is being made right now must not be taken for one that a killed app left behind. */
    fun mayTouch(state: CutState, cutting: Boolean) = !cutting || (state != CutState.WRITING && state != CutState.READY)

    /**
     * Counts with the time since the phone started, so changing the clock does nothing. That time starts again with the
     * phone, and then the 24 hours do too: the full version may go late, never early.
     */
    fun waitFor(e: CutEntry, elapsedMs: Long, boot: Int): Wait = when {
        boot != e.boot || elapsedMs < e.elapsedMs -> Wait.OTHER_BOOT
        elapsedMs - e.elapsedMs >= KEEP_MS -> Wait.DUE
        else -> Wait.WAIT
    }

    /** When the clean up job must run, or null when no full version is kept. */
    fun nextCheckMs(entries: List<CutEntry>, elapsedMs: Long): Long? =
        entries.filter { it.state == CutState.KEPT }.minOfOrNull { (it.elapsedMs + KEEP_MS - elapsedMs).coerceIn(RETRY_MS, KEEP_MS) }

    /** In the trash the name must be the same too: that is the check before the full version is deleted. */
    fun placeOfFull(e: CutEntry, row: Row): Place {
        val same = row.size == e.fullSize && (row.place != Place.TRASHED || e.state == CutState.READY || row.name == e.fullName)
        return if (same) row.place else Place.MISSING
    }

    /** Android knows the size of a video only once it is visible, so before that the name decides. */
    fun placeOfCut(e: CutEntry, row: Row): Place =
        if (if (e.cutSize > 0) row.size == e.cutSize else row.name == e.cutName) row.place else Place.MISSING

    /** How a cut ended, for the message to the user. Null: not on the list any more, or Android gives no answer. */
    fun result(state: CutState?, full: Place?, cut: Place?): FullVersions.Result = when {
        state == CutState.KEPT || state == CutState.GONE || (state == CutState.READY && cut == Place.VISIBLE) -> FullVersions.Result.CUT
        state == CutState.READY -> FullVersions.Result.LATER
        full == Place.MISSING || full == Place.TRASHED -> FullVersions.Result.DELETED // by the user, meanwhile
        else -> FullVersions.Result.FAILED
    }

    fun enoughSpace(freeBytes: Long, fullBytes: Long) = freeBytes >= fullBytes + SPARE_BYTES

    /** "Nocturne_x.mp4" gives "Nocturne_x_cut.mp4". */
    fun cutName(fullName: String) = fullName.removeSuffix(".mp4") + "_cut.mp4"
}

/** What [CutKeeper] needs from Android. Every change may throw. */
interface CutStore {
    /** Null when Android gives no answer. That is not the same as a missing video. */
    fun look(id: Long): Row?
    fun publish(e: CutEntry)
    fun setTrashed(id: Long, trashed: Boolean)
    /** Deletes the video only if it is still in [place]. */
    fun delete(id: Long, place: Place)
    fun opens(id: Long): Boolean
    fun entries(): List<CutEntry>
    /** Throws when the entry is not safely on disk. */
    fun save(e: CutEntry)
    fun forget(e: CutEntry)
    fun elapsedMs(): Long
    fun boot(): Int
    fun log(msg: String, e: Throwable? = null)
}

/** Takes every cut to its end, one saved step at a time: the full version and the cut one are never both gone. */
class CutKeeper(private val store: CutStore) {
    enum class Undo { DONE, BOTH_KEPT, TOO_LATE, FAILED, NOTHING }

    /** Goes on with [entry] until there is nothing more to do now. */
    fun settle(entry: CutEntry) {
        // Read again: a cut may have been finished since the caller read the list.
        var e = store.entries().find { it.cutId == entry.cutId } ?: return
        var last: CutRules.Step? = null
        while (true) {
            val fullRow = store.look(e.fullId) ?: return
            val cutRow = store.look(e.cutId) ?: return
            val full = CutRules.placeOfFull(e, fullRow)
            val cut = CutRules.placeOfCut(e, cutRow)
            val step = CutRules.next(e.state, full, cut, CutRules.waitFor(e, store.elapsedMs(), store.boot()))
            if (step == CutRules.Step.NOTHING) return
            store.log("start cut ${e.cutId}: ${e.state}, full $full, cut $cut: $step")
            if (step == last) return // it changed nothing: try again another time
            last = step
            when (step) {
                CutRules.Step.NOTHING -> return
                CutRules.Step.FORGET -> { store.forget(e); return }
                CutRules.Step.DROP_CUT -> store.delete(e.cutId, Place.PENDING)
                CutRules.Step.PUBLISH -> store.publish(e)
                CutRules.Step.TRASH -> {
                    setTrashed(e, true)
                    // Not possible on this phone: back to only the full video.
                    val now = store.look(e.fullId) ?: return
                    if (CutRules.placeOfFull(e, now) == Place.VISIBLE) {
                        store.delete(e.cutId, Place.VISIBLE)
                        store.forget(e)
                        return
                    }
                }
                CutRules.Step.START_CLOCK -> e = saved(startClock(e).copy(cutSize = if (e.cutSize > 0) e.cutSize else cutRow.size, fullName = fullRow.name))
                CutRules.Step.DELETE_FULL -> store.delete(e.fullId, Place.TRASHED)
                CutRules.Step.BRING_BACK -> {
                    setTrashed(e, false)
                    val now = store.look(e.fullId) ?: return
                    if (CutRules.placeOfFull(e, now) == Place.TRASHED) {
                        saved(startClock(e)) // a new 24 hours, so there is time to try again
                        return
                    }
                }
                CutRules.Step.FINISH_UNDO ->
                    if (store.opens(e.fullId)) store.delete(e.cutId, Place.VISIBLE) else e = saved(e.copy(state = CutState.GONE))
                CutRules.Step.GIVE_UP -> e = saved(e.copy(state = CutState.GONE))
            }
        }
    }

    fun undo(cutId: Long): Undo {
        // Its last step could not be saved. That comes first, it also notes the name the full version has in the trash.
        store.entries().find { it.cutId == cutId && it.state == CutState.READY }?.let {
            settle(it)
            if (store.entries().any { e -> e.cutId == cutId && e.state == CutState.READY }) return Undo.FAILED
        }
        val e = store.entries().find { it.cutId == cutId && (it.state == CutState.KEPT || it.state == CutState.UNDO) } ?: return Undo.NOTHING
        val undoing = saved(e.copy(state = CutState.UNDO))
        settle(undoing)
        val back = CutRules.placeOfFull(undoing, store.look(e.fullId) ?: return Undo.FAILED) == Place.VISIBLE
        val left = store.entries().find { it.cutId == cutId }?.state
        return when {
            back && left == null -> Undo.DONE
            back -> Undo.BOTH_KEPT
            left == null || left == CutState.GONE -> Undo.TOO_LATE
            else -> Undo.FAILED
        }
    }

    /**
     * A finished cut that could not be shown is given up, because the user is told now that only the full video is there.
     * Without this it would be shown at some later time. Only a cut that a killed app left behind goes on later.
     */
    fun dropIfNotShown(cutId: Long) {
        val e = store.entries().find { it.cutId == cutId && it.state == CutState.READY } ?: return
        if (CutRules.placeOfCut(e, store.look(cutId) ?: return) == Place.PENDING) settle(saved(e.copy(state = CutState.WRITING)))
    }

    /**
     * What to delete when the user chose video [id]. If its start was cut while the question was still open, that is the
     * cut video by now: the full version in the trash keeps its 24 hours.
     */
    fun toDelete(id: Long): Long {
        val e = store.entries().find { it.fullId == id && (it.state == CutState.KEPT || it.state == CutState.READY) } ?: return id
        val full = CutRules.placeOfFull(e, store.look(id) ?: return id)
        val cut = CutRules.placeOfCut(e, store.look(e.cutId) ?: return id)
        return if (full == Place.TRASHED && cut == Place.VISIBLE) e.cutId else id
    }

    /** A refusal is only logged: where the full version is afterwards decides how it goes on. */
    private fun setTrashed(e: CutEntry, trashed: Boolean) {
        try {
            store.setTrashed(e.fullId, trashed)
        } catch (x: Exception) {
            store.log("full version ${e.fullId}, trashed=$trashed: refused", x)
        }
    }

    private fun startClock(e: CutEntry) = e.copy(state = CutState.KEPT, elapsedMs = store.elapsedMs(), boot = store.boot())

    private fun saved(e: CutEntry): CutEntry { store.save(e); return e }
}
