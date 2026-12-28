package com.nocturne.rec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private const val ID = 10L

private class Died : Error("app killed")

/** A phone in memory with one recording that nobody can see yet. [killAt] kills the app before or after the change with that number. */
private class FakeRecordings(val plays: Boolean) : RecordingStore {
    val rows = mutableMapOf(ID to Place.PENDING)
    val list = mutableSetOf(ID)
    var publish: () -> Boolean = { true }
    var answers = true
    var writing = 0L
    var killAt = -1
    var changes = 0

    private fun change(what: () -> Unit) {
        val n = changes++
        if (killAt == 2 * n) throw Died()
        what()
        if (killAt == 2 * n + 1) throw Died()
    }

    override fun ids() = list.toList()
    override fun isWriting(id: Long) = id == writing
    override fun remember(id: Long) = change { list += id }
    override fun forget(id: Long) = change { list -= id }
    override fun look(id: Long) = if (answers) rows[id] ?: Place.MISSING else null
    override fun opens(id: Long) = plays
    override fun publish(id: Long) = change { if (publish() && id in rows) rows[id] = Place.VISIBLE }
    override fun delete(id: Long) = change { rows.remove(id) }
    override fun log(msg: String, e: Throwable?) = Unit

    fun end(finished: Boolean) = RecordingKeeper(this).end(ID, finished)
    fun appStart() = RecordingKeeper(this).showLeft()
}

class RecordingKeeperTest {
    @Test fun aRecordingIsShownAndThenForgotten() {
        val p = FakeRecordings(plays = true)
        assertEquals(Place.VISIBLE, p.end(finished = true))
        assertEquals(mapOf(ID to Place.VISIBLE), p.rows)
        assertTrue(p.list.isEmpty())
    }

    @Test fun aFinishedRecordingIsShownNextTimeWhenTheAppDiedFirst() {
        val never = FakeRecordings(plays = true).apply { appStart() } // died before it even came to the end
        assertEquals(mapOf(ID to Place.VISIBLE), never.rows)
        for (k in 0..20) {
            val p = FakeRecordings(plays = true).apply { killAt = k }
            val died = try { p.end(finished = true); false } catch (_: Died) { true }
            p.killAt = -1
            p.appStart()
            assertEquals("kill $k", mapOf(ID to Place.VISIBLE), p.rows)
            assertTrue("kill $k", p.list.isEmpty())
            if (!died) { assertTrue(k >= 4); return }
        }
        fail("never ran to the end")
    }

    @Test fun aRecordingThatCouldNotBeShownIsNotCalledSavedAndIsTriedAgain() {
        for (bad in listOf<() -> Boolean>({ false }, { error("refused") })) {
            val p = FakeRecordings(plays = true).apply { publish = bad }
            assertEquals(Place.PENDING, p.end(finished = true))
            p.appStart()
            assertEquals("still not", setOf(ID), p.list)
            p.publish = { true }
            p.appStart()
            assertEquals(mapOf(ID to Place.VISIBLE), p.rows)
            assertTrue(p.list.isEmpty())
        }
    }

    @Test fun aVideoThatPlaysIsKeptAlsoWhenItsEndReportedAnError() {
        val p = FakeRecordings(plays = true)
        assertEquals(Place.VISIBLE, p.end(finished = false))
        assertEquals(mapOf(ID to Place.VISIBLE), p.rows)
    }

    @Test fun aFileWithoutAVideoIsDeleted() {
        val p = FakeRecordings(plays = false)
        assertEquals(Place.MISSING, p.end(finished = false))
        assertTrue(p.rows.isEmpty() && p.list.isEmpty())
    }

    @Test fun afterAKillNothingIsEverDeletedAndOnlyOurOwnListIsTouched() {
        val broken = FakeRecordings(plays = false).apply { appStart() }
        assertEquals("does not play now: looked at again next time", mapOf(ID to Place.PENDING) to setOf(ID), broken.rows to broken.list)
        val older = FakeRecordings(plays = true).apply { list.clear(); appStart() }
        assertEquals(mapOf(ID to Place.PENDING), older.rows)
        val writing = FakeRecordings(plays = true).apply { writing = ID; appStart() }
        assertEquals(mapOf(ID to Place.PENDING) to setOf(ID), writing.rows to writing.list)
        val gone = FakeRecordings(plays = true).apply { rows.clear(); appStart() }
        assertTrue(gone.list.isEmpty())
    }

    @Test fun withoutAnAnswerFromAndroidItIsLookedAtAgain() {
        val p = FakeRecordings(plays = true).apply { answers = false }
        p.appStart()
        assertEquals(0, p.changes)
        assertEquals(Place.PENDING, p.end(finished = true))
        assertEquals(setOf(ID), p.list)
    }
}
