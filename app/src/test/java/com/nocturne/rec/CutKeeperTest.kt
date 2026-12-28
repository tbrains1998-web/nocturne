package com.nocturne.rec

import com.nocturne.rec.CutRules.Step
import com.nocturne.rec.CutRules.Wait
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private const val FULL = 10L
private const val CUT = 11L
private const val DAY = CutRules.KEEP_MS

private class Killed : Error("app killed")

/** A phone in memory. [killAt] kills the app before or after the change with that number, [meanwhile] is the user after it. */
private class FakePhone : CutStore {
    val rows = mutableMapOf(
        FULL to Row(Place.VISIBLE, "Nocturne_1.mp4", 5000, takenMs = 1_000_000, addedSec = 1000),
        CUT to Row(Place.PENDING, "Nocturne_1_cut.mp4"),
    )
    val disk = mutableMapOf<Long, CutEntry>()
    var now = 1_000L
    var bootCount = 7
    var answers = true
    var trashWorks = true
    var deleteWorks = true
    var publishWorks = true
    var saveWorks: (CutEntry) -> Boolean = { true }
    var opens = true
    var killAt = -1
    var meanwhile: ((Int) -> Unit)? = null
    var changes = 0
    var fullDeletedByApp = false

    private fun change(what: () -> Unit) {
        val n = changes++
        if (killAt == 2 * n) throw Killed()
        what()
        meanwhile?.invoke(n)
        if (killAt == 2 * n + 1) throw Killed()
    }

    fun put(id: Long, place: Place) { rows[id] = rows.getValue(id).copy(place = place) }
    fun place(id: Long) = rows[id]?.place ?: Place.MISSING

    override fun look(id: Long) = if (answers) rows[id] ?: Row(Place.MISSING) else null
    override fun publish(e: CutEntry) = change {
        if (!publishWorks) throw IllegalStateException("no answer")
        rows[e.cutId]?.let { rows[e.cutId] = it.copy(place = Place.VISIBLE, size = 4000) }
    }

    override fun setTrashed(id: Long, trashed: Boolean) = change {
        if (!trashWorks) throw SecurityException("no trash")
        if (id in rows) put(id, if (trashed) Place.TRASHED else Place.VISIBLE)
    }

    override fun delete(id: Long, place: Place) = change {
        if (!deleteWorks) throw SecurityException("no delete")
        if (this.place(id) == place) {
            // The one rule that must never break: something that can be watched is always left.
            if (id == FULL) {
                assertEquals("only from the trash", Place.TRASHED, place)
                fullDeletedByApp = true
            } else if (place != Place.PENDING) {
                assertEquals("the full version must be back first", Place.VISIBLE, this.place(FULL))
                assertTrue(opens || !trashWorks)
            }
            rows.remove(id)
        }
    }

    override fun opens(id: Long) = opens
    override fun entries() = disk.values.toList()
    override fun save(e: CutEntry) = change {
        check(saveWorks(e)) { "disk full" }
        disk[e.cutId] = CutEntry.decode(e.encode())!!
    }
    override fun forget(e: CutEntry) = change { disk.remove(e.cutId) }
    override fun elapsedMs() = now
    override fun boot() = bootCount
    override fun log(msg: String, e: Throwable?) = Unit

    val state get() = disk[CUT]?.state
    fun tidy() = entries().forEach { CutKeeper(this).settle(it) }
    fun undo() = CutKeeper(this).undo(CUT)
    fun result() = CutRules.result(state, look(FULL)?.place, look(CUT)?.place)
}

class CutKeeperTest {
    private val entry = CutEntry(CutState.READY, CUT, FULL, 2300, 1_000_000, "Nocturne_1_cut.mp4", "Nocturne_1.mp4", 5000)

    private fun ready() = FakePhone().apply { disk[CUT] = entry }
    private fun kept() = ready().apply { tidy(); changes = 0 }

    // ---- the normal way ----

    @Test fun aReadyCutIsShownAndTheFullVersionGoesToTheTrash() {
        val p = kept()
        assertEquals(Place.VISIBLE, p.place(CUT))
        assertEquals(Place.TRASHED, p.place(FULL))
        assertEquals(entry.copy(state = CutState.KEPT, cutSize = 4000, elapsedMs = 1_000, boot = 7), p.disk[CUT])
    }

    @Test fun aHalfMadeCutIsRemovedAndTheFullVideoIsNotTouched() {
        val p = ready().apply { disk[CUT] = entry.copy(state = CutState.WRITING); tidy() }
        assertEquals(mapOf(FULL to Place.VISIBLE), p.rows.mapValues { it.value.place })
        assertNull(p.state)
    }

    @Test fun aPhoneWithoutTrashKeepsOnlyTheFullVideo() {
        val p = ready().apply { trashWorks = false; tidy() }
        assertEquals(mapOf(FULL to Place.VISIBLE), p.rows.mapValues { it.value.place })
        assertNull(p.state)
    }

    @Test fun anOldLookAtTheListDoesNotRemoveACutThatIsReadyByNow() {
        val p = ready()
        CutKeeper(p).settle(entry.copy(state = CutState.WRITING)) // read just before the cut was finished
        assertEquals(listOf(CutState.KEPT, Place.TRASHED, Place.VISIBLE), listOf(p.state, p.place(FULL), p.place(CUT)))
    }

    // ---- killed at every step ----

    @Test fun killedAtAnyStepOfTheCutItIsFinishedNextTime() {
        for (k in 0..40) {
            val p = ready().apply { killAt = k }
            val killed = try { p.tidy(); false } catch (_: Killed) { true }
            assertTrue("kill $k", p.place(FULL) != Place.MISSING)
            p.killAt = -1
            p.tidy()
            assertEquals("kill $k", listOf(CutState.KEPT, Place.TRASHED, Place.VISIBLE), listOf(p.state, p.place(FULL), p.place(CUT)))
            if (!killed) { assertTrue(k >= 6); return }
        }
        fail("never ran to the end")
    }

    @Test fun killedAtAnyStepOfTheUndoItIsFinishedNextTime() {
        for (k in 0..40) {
            val p = kept().apply { killAt = k }
            val killed = try { p.undo(); false } catch (_: Killed) { true }
            assertTrue("kill $k", p.place(FULL) == Place.VISIBLE || p.place(CUT) == Place.VISIBLE)
            p.killAt = -1
            p.tidy()
            if (k == 0) assertEquals("not even saved: as before", CutState.KEPT, p.state)
            else assertEquals("kill $k", listOf(null, Place.VISIBLE, Place.MISSING), listOf(p.state, p.place(FULL), p.place(CUT)))
            if (!killed) { assertTrue(k >= 8); return }
        }
        fail("never ran to the end")
    }

    @Test fun aPhoneWithoutTrashKilledAtAnyStepStillHasTheFullVideo() {
        for (k in 0..20) {
            val p = ready().apply { trashWorks = false; killAt = k }
            try { p.tidy() } catch (_: Killed) { }
            p.killAt = -1
            p.tidy()
            assertEquals("kill $k", mapOf(FULL to Place.VISIBLE), p.rows.mapValues { it.value.place })
        }
    }

    // ---- the user in between ----

    @Test fun whateverTheUserDoesBetweenTwoStepsTheOtherVideoStays() {
        var cases = 0
        for (id in listOf(FULL, CUT)) for (to in listOf(Place.MISSING, Place.TRASHED, Place.VISIBLE)) for (n in 0..3) for (undo in listOf(false, true)) {
            val p = if (undo) kept() else ready()
            val other = if (id == FULL) CUT else FULL
            var otherWasThere = false
            p.meanwhile = {
                if (it == n && id in p.rows) {
                    otherWasThere = other in p.rows
                    if (to == Place.MISSING) p.rows.remove(id) else p.put(id, to)
                    cases++
                }
            }
            if (undo) p.undo() else p.tidy()
            p.meanwhile = null
            p.tidy()
            val what = "$id to $to after change $n, undo=$undo: ${p.rows.mapValues { it.value.place }} ${p.state}"
            assertFalse(what, p.fullDeletedByApp)
            assertTrue(what, if (to == Place.MISSING) !otherWasThere || other in p.rows else p.rows.isNotEmpty())
        }
        assertTrue("$cases", cases > 30)
    }

    @Test fun aRecordingDeletedWhileItIsCutDoesNotComeBackAsACut() {
        val gone = ready().apply { rows.remove(FULL); tidy() }
        assertTrue(gone.rows.isEmpty())
        val trashed = ready().apply { put(FULL, Place.TRASHED); tidy() }
        assertEquals("the user's own trash is left alone", mapOf(FULL to Place.TRASHED), trashed.rows.mapValues { it.value.place })
        assertNull(trashed.state)
    }

    @Test fun deletingTheCutLeavesTheFullVersionItsDay() {
        val p = kept().apply { rows.remove(CUT); now += DAY - 1; tidy() }
        assertEquals(Place.TRASHED, p.place(FULL))
        p.now += 1
        p.tidy()
        assertTrue(p.rows.isEmpty())
        assertNull(p.state)
    }

    @Test fun emptiedTrashLeavesTheCutAndSaysUndoIsOver() {
        val p = kept().apply { rows.remove(FULL) }
        assertEquals(CutKeeper.Undo.TOO_LATE, p.undo())
        assertEquals(Place.VISIBLE, p.place(CUT))
        assertEquals(CutState.GONE, p.state)
    }

    @Test fun aFullVersionTheUserBroughtBackIsNeverDeleted() {
        val p = kept().apply { put(FULL, Place.VISIBLE); now += 2 * DAY; tidy() }
        assertEquals(Place.VISIBLE, p.place(FULL))
        p.put(FULL, Place.TRASHED) // later the user throws it away again: Android's own 30 days
        p.tidy()
        assertEquals(Place.TRASHED, p.place(FULL))
    }

    // ---- 24 hours ----

    @Test fun theFullVersionGoesAfterADayAndTheCutStays() {
        val p = kept().apply { now += DAY - 1; tidy() }
        assertEquals(Place.TRASHED, p.place(FULL))
        p.now += 1
        p.tidy()
        assertEquals(Place.MISSING, p.place(FULL))
        assertEquals(Place.VISIBLE, p.place(CUT))
        assertEquals("still knows how much was cut", CutState.GONE to 2300L, p.state to p.disk.getValue(CUT).cutMs)
        p.rows.remove(CUT)
        p.tidy()
        assertNull(p.state)
    }

    @Test fun aRestartedPhoneCountsTheDayAgain() {
        val p = kept().apply { bootCount++; now = 5 * DAY; tidy() }
        assertEquals("restarted, up for 5 days", Place.TRASHED, p.place(FULL))
        p.now += DAY - 1
        p.tidy()
        assertEquals(Place.TRASHED, p.place(FULL))
        p.now += 1
        p.tidy()
        assertEquals(Place.MISSING, p.place(FULL))
    }

    @Test fun withoutABootCountItIsStillNeverEarly() {
        val e = entry.copy(state = CutState.KEPT, elapsedMs = 10 * DAY, boot = -1)
        assertEquals(Wait.OTHER_BOOT, CutRules.waitFor(e, 1_000, -1))
        assertEquals(Wait.WAIT, CutRules.waitFor(e, 11 * DAY - 1, -1))
        assertEquals(Wait.DUE, CutRules.waitFor(e, 11 * DAY, -1))
    }

    @Test fun onlyTheVeryVideoThatWasPutAwayIsDeleted() {
        for (other in listOf(Row(Place.TRASHED, "Holiday.mp4", 5000), Row(Place.TRASHED, "Nocturne_1.mp4", 5001))) {
            val p = kept().apply { rows[FULL] = other; now += 2 * DAY; tidy() }
            assertEquals(other, p.rows[FULL])
            assertEquals(CutState.GONE, p.state)
        }
    }

    @Test fun whenAndroidDoesNotAnswerNothingHappens() {
        val p = kept().apply { now += 2 * DAY; answers = false; tidy() }
        assertEquals(CutState.KEPT, p.state)
        assertEquals(0, p.changes)
        assertEquals(CutKeeper.Undo.FAILED, p.undo())
        p.answers = true
        p.tidy()
        assertEquals("the undo goes on next time", listOf(null, Place.VISIBLE, Place.MISSING), listOf(p.state, p.place(FULL), p.place(CUT)))
    }

    @Test fun theCleanUpJobRunsForTheFirstOneThatIsDue() {
        assertNull(CutRules.nextCheckMs(listOf(entry.copy(state = CutState.GONE)), 0))
        val a = entry.copy(state = CutState.KEPT, elapsedMs = 1_000)
        val b = entry.copy(state = CutState.KEPT, elapsedMs = 5_000)
        assertEquals(DAY - 9_000, CutRules.nextCheckMs(listOf(b, a), 10_000))
        assertEquals("a delete that did not work is not tried in a loop", CutRules.RETRY_MS, CutRules.nextCheckMs(listOf(a), 3 * DAY))
    }

    // ---- undo ----

    @Test fun undoBringsTheFullVersionBackAndOnlyOnce() {
        val p = kept()
        assertEquals(CutKeeper.Undo.DONE, p.undo())
        assertEquals(mapOf(FULL to Place.VISIBLE), p.rows.mapValues { it.value.place })
        assertEquals(CutKeeper.Undo.NOTHING, p.undo())
        p.now += 2 * DAY
        p.tidy()
        assertEquals(Place.VISIBLE, p.place(FULL))
    }

    @Test fun undoWorksWhenTheUserAlreadyBroughtTheFullVersionBack() {
        val p = kept().apply { rows[FULL] = Row(Place.VISIBLE, "Nocturne_1 (1).mp4", 5000) }
        assertEquals(CutKeeper.Undo.DONE, p.undo())
        assertEquals(setOf(FULL), p.rows.keys)
    }

    @Test fun aFullVersionThatDoesNotOpenKeepsBoth() {
        val p = kept().apply { opens = false }
        assertEquals(CutKeeper.Undo.BOTH_KEPT, p.undo())
        assertEquals(mapOf(FULL to Place.VISIBLE, CUT to Place.VISIBLE), p.rows.mapValues { it.value.place })
    }

    @Test fun anUndoThatFailsCanBeTriedAgainForAnotherDay() {
        val p = kept().apply { now += DAY - 1; trashWorks = false }
        assertEquals(CutKeeper.Undo.FAILED, p.undo())
        p.now += DAY - 1
        p.trashWorks = true
        p.tidy()
        assertEquals(CutKeeper.Undo.DONE, p.undo())
    }

    @Test fun aCutThatWasChangedMeanwhileIsNotDeletedByUndo() {
        val p = kept().apply { rows[CUT] = Row(Place.VISIBLE, "Nocturne_1_cut.mp4", 1234) }
        assertEquals(CutKeeper.Undo.DONE, p.undo())
        assertEquals(setOf(FULL, CUT), p.rows.keys)
    }

    // ---- a step that does not work ----

    /** The disk is full when the 24 hours should begin: the full version is in the trash, the list still says READY. */
    private fun diskFull() = ready().apply {
        saveWorks = { it.state != CutState.KEPT }
        assertTrue(runCatching { tidy() }.isFailure)
        assertEquals(listOf(CutState.READY, Place.TRASHED, Place.VISIBLE), listOf(state, place(FULL), place(CUT)))
    }

    @Test fun aFullDiskAtTheLastStepIsStillACutForTheUser() = assertEquals(FullVersions.Result.CUT, diskFull().result())

    @Test fun undoAfterAFullDiskIsNotSilent() {
        val p = diskFull()
        assertTrue("told that it did not work", runCatching { p.undo() }.isFailure)
        assertEquals(Place.VISIBLE, p.place(CUT))
        p.saveWorks = { true }
        assertEquals(CutKeeper.Undo.DONE, p.undo())
        assertEquals(mapOf(FULL to Place.VISIBLE), p.rows.mapValues { it.value.place })
    }

    @Test fun undoWithoutAnAnswerFromAndroidIsNotSilent() {
        val p = diskFull().apply { saveWorks = { true }; answers = false }
        assertEquals(CutKeeper.Undo.FAILED, p.undo())
        assertEquals(CutState.READY, p.state)
    }

    @Test fun aCutThatCouldNotBeShownDoesNotComeLater() {
        val p = ready().apply { publishWorks = false }
        assertTrue(runCatching { p.tidy() }.isFailure)
        CutKeeper(p).dropIfNotShown(CUT)
        assertEquals("the user is told that nothing was cut", FullVersions.Result.FAILED, p.result())
        p.publishWorks = true
        p.tidy()
        assertEquals(mapOf(FULL to Place.VISIBLE), p.rows.mapValues { it.value.place })
        assertNull(p.state)
    }

    @Test fun aCutThatIsNotShownAndNotRemovedEitherIsRemovedNextTime() {
        val p = ready().apply { publishWorks = false; deleteWorks = false }
        runCatching { p.tidy() }
        runCatching { CutKeeper(p).dropIfNotShown(CUT) }
        assertEquals(FullVersions.Result.FAILED, p.result())
        p.publishWorks = true
        p.deleteWorks = true
        p.tidy()
        assertEquals(mapOf(FULL to Place.VISIBLE), p.rows.mapValues { it.value.place })
    }

    @Test fun aCutThatIsShownIsNeverDropped() {
        for (p in listOf(kept(), diskFull(), kept().apply { undo() })) {
            val before = p.rows.toMap() to p.state
            CutKeeper(p).dropIfNotShown(CUT)
            assertEquals(before, p.rows.toMap() to p.state)
        }
    }

    @Test fun whenNobodyKnowsHowItEndedTheUserIsNotToldAnythingWrong() {
        val p = ready().apply { answers = false; tidy() }
        CutKeeper(p).dropIfNotShown(CUT)
        assertEquals(CutState.READY, p.state)
        assertEquals(FullVersions.Result.LATER, p.result())
    }

    @Test fun aRecordingTheUserDeletedMeanwhileGetsNoMessage() {
        for (to in listOf(Place.MISSING, Place.TRASHED)) {
            val p = ready().apply { if (to == Place.MISSING) rows.remove(FULL) else put(FULL, to); tidy() }
            assertEquals(FullVersions.Result.DELETED, p.result())
        }
    }

    // ---- "Delete?" was still open when the cut ended ----

    @Test fun deletingTheFullVideoAfterItWasCutDeletesTheCutOne() {
        for (p in listOf(kept(), diskFull())) {
            assertEquals(CUT, CutKeeper(p).toDelete(FULL))
            assertEquals(CUT, CutKeeper(p).toDelete(CUT))
        }
    }

    @Test fun otherwiseTheVideoTheUserChoseIsDeleted() {
        val writing = ready().apply { disk[CUT] = entry.copy(state = CutState.WRITING) }
        val undone = kept().apply { undo() }
        val broughtBack = kept().apply { put(FULL, Place.VISIBLE) }
        val cutGone = kept().apply { rows.remove(CUT) }
        val notOurs = kept().apply { put(FULL, Place.VISIBLE); tidy(); put(FULL, Place.TRASHED) }
        for (p in listOf(ready(), writing, undone, broughtBack, cutGone, notOurs)) assertEquals("${p.state}", FULL, CutKeeper(p).toDelete(FULL))
        assertEquals(99L, CutKeeper(kept()).toDelete(99))
    }

    // ---- small rules ----

    @Test fun theAppOpenedDuringACutLeavesThatCutAlone() {
        for (s in CutState.entries) {
            assertTrue(CutRules.mayTouch(s, cutting = false))
            assertEquals(s != CutState.WRITING && s != CutState.READY, CutRules.mayTouch(s, cutting = true))
        }
    }

    @Test fun theFullVersionIsDeletedInOneCaseOnly() {
        for (s in CutState.entries) for (full in Place.entries) for (cut in Place.entries) for (w in Wait.entries) {
            val delete = CutRules.next(s, full, cut, w) == Step.DELETE_FULL
            assertEquals("$s $full $cut $w", s == CutState.KEPT && full == Place.TRASHED && w == Wait.DUE, delete)
        }
    }

    @Test fun aDamagedEntryIsNotRead() {
        assertEquals(entry, CutEntry.decode(entry.encode()))
        for (s in listOf("", "READY\n11", entry.encode() + "\n1", entry.encode().replace("READY", "OLD"), entry.encode().replace("5000", "x"))) {
            assertNull(CutEntry.decode(s))
        }
        assertNotNull(CutEntry.decode(entry.copy(fullName = "a b|c.mp4").encode()))
    }

    // What stays free is for the next recording: the full version keeps its space for 24 hours.
    @Test fun spaceForTheWholeVideoAndTheNextRecordingIsNeeded() {
        assertTrue(CutRules.enoughSpace(3_000_000_000, 1_000_000_000))
        assertFalse(CutRules.enoughSpace(2_999_999_999, 1_000_000_000))
    }

    @Test fun theCutHasItsOwnName() = assertEquals("Nocturne_1_cut.mp4", CutRules.cutName("Nocturne_1.mp4"))
}
