package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 395: nothing watched or marked without network is lost, and the later change stands. */
class SyncWaitingTest {
    private fun film(id: String, watched: Boolean, at: Long) = SyncWaiting.Mark(id, "movie", id, null, null, watched, at)
    private fun place(id: String, position: Long, at: Long) = SyncWaiting.Place(id, id, id, "movie", id, null, null, position, 100, at)
    private fun theirs(gone: Boolean, at: Long) = SyncWaiting.Theirs(gone, at)

    @Test fun whatWasMadeWaitsInItsOrderWithItsOwnTime() {
        val w = SyncWaiting()
        w.mark(film("a", true, 10)); w.mark(film("b", false, 20)); w.mark(film("c", true, 30))
        assertEquals(listOf("a" to 10L, "b" to 20L, "c" to 30L), w.fresh(false).marks.map { it.video to it.at })
    }

    @Test fun ofTwoOppositeMarksTheLaterStands() {
        val w = SyncWaiting()
        w.mark(film("a", true, 10)); w.mark(film("a", false, 20))
        assertFalse(w.all().marks.single().watched)
        // An older one that comes in afterwards changes nothing.
        w.mark(film("a", true, 15))
        assertFalse(w.all().marks.single().watched)
    }

    @Test fun aNewerMarkMadeWhileSendingStays() {
        val w = SyncWaiting()
        val first = film("a", true, 10)
        w.mark(first)
        w.mark(film("a", false, 20))
        w.over(first)
        assertEquals(20L, w.all().marks.single().at)
    }

    @Test fun aNewerPositionReachedWhileSendingStays() {
        for (keep in listOf(true, false)) {
            val w = SyncWaiting()
            val first = place("a", 5, 10)
            w.place(first)
            w.place(place("a", 9, 20))
            // The answer to the older one: the newer one still has to go.
            w.over(first, keep)
            assertEquals(9L, w.all().places.single().positionMs)
            assertEquals(9L, w.fresh(true).places.single().positionMs)
        }
    }

    @Test fun aPositionReachedWhileItsRemovalIsSentStaysAndTheOtherWayRound() {
        val w = SyncWaiting()
        w.takeAway(listOf("a"), 10)
        val removal = w.all().gone.single()
        w.place(place("a", 7, 20))
        w.over(removal)
        assertEquals(7L, w.all().places.single().positionMs)
        assertTrue(w.all().gone.isEmpty())

        val position = w.all().places.single()
        w.takeAway(listOf("a"), 30)
        w.over(position, keep = true)
        assertTrue(w.all().places.isEmpty())
        assertEquals(30L, w.all().gone.single().at)
    }

    @Test fun whatIsKeptForOneProfileHoldsNothingOfAnothers() {
        val one = SyncWaiting().apply { mark(film("a", true, 10)); place(place("b", 5, 10)) }
        val two = SyncWaiting().apply { mark(film("c", false, 20)); takeAway(listOf("b"), 20) }
        val oneAgain = SyncWaiting.fromJson(one.toJson()).all()
        val twoAgain = SyncWaiting.fromJson(two.toJson()).all()
        assertEquals(listOf("a"), oneAgain.marks.map { it.video })
        assertEquals(listOf("b") to 0, oneAgain.places.map { it.key } to oneAgain.gone.size)
        assertEquals(listOf("c"), twoAgain.marks.map { it.video })
        assertEquals(0 to listOf("b"), twoAgain.places.size to twoAgain.gone.map { it.key })
    }

    @Test fun aPositionIsWrittenDownOnceAndSentWithItsNewest() {
        val w = SyncWaiting()
        assertTrue(w.place(place("a", 5, 10)))
        assertFalse(w.place(place("a", 9, 15)))
        val now = w.fresh(true).places.single()
        assertEquals(9L, now.positionMs)
        // On the account: not sent again, and the next position needs no new writing.
        w.over(now, keep = true)
        assertTrue(w.fresh(true).places.isEmpty() && w.all().places.isEmpty())
        assertFalse(w.place(place("a", 12, 20)))
        assertEquals(12L, w.fresh(true).places.single().positionMs)
        assertFalse(w.forgetSent())
    }

    @Test fun aPositionTakenAwayIsNotSentAndOneAfterItIs() {
        val w = SyncWaiting()
        w.place(place("a", 5, 10))
        w.takeAway(listOf("a"), 20)
        assertTrue(w.all().places.isEmpty())
        assertEquals(20L, w.all().gone.single().at)
        // Started again afterwards: the removal is void and the position is written down again.
        assertTrue(w.place(place("a", 6, 30)))
        assertTrue(w.all().gone.isEmpty())
        // One from before the removal never comes back.
        w.takeAway(listOf("a"), 40)
        assertFalse(w.place(place("a", 7, 35)))
        assertTrue(w.all().places.isEmpty())
    }

    @Test fun afterARestartEverythingIsStillThereAndIsLookedAtFirst() {
        val w = SyncWaiting()
        w.mark(film("a", true, 10)); w.mark(SyncWaiting.Mark("s", "series", "S", 1, 2, false, 11))
        w.place(place("b", 5, 12)); w.takeAway(listOf("c"), 13)
        val again = SyncWaiting.fromJson(w.toJson())
        assertEquals(w.all(), again.all())
        // Nothing of it goes with the quick sends: the account's own changes are read before.
        assertTrue(again.fresh(true).isEmpty)
        again.mark(film("d", true, 14))
        assertEquals(listOf("d"), again.fresh(true).marks.map { it.video })
        assertTrue(SyncWaiting.fromJson(null).isEmpty && SyncWaiting.fromJson("broken").isEmpty)
    }

    @Test fun afterARestartTheTvsNewestPositionGoes() {
        val w = SyncWaiting()
        w.place(place("a", 5, 10))
        val again = SyncWaiting.fromJson(w.toJson())
        again.refresh { place("a", 60, 70) }
        assertEquals(60L to 70L, again.all().places.single().let { it.positionMs to it.at })
        assertTrue(again.fresh(true).isEmpty)
    }

    @Test fun whatFailedWaitsForTheNextFetch() {
        val w = SyncWaiting()
        w.mark(film("a", true, 10))
        val batch = w.fresh(true)
        w.tried(batch)
        assertTrue(w.fresh(true).isEmpty)
        assertEquals(1, w.all().marks.size)
    }

    @Test fun aLaterChangeOnAnotherDeviceStands() {
        val w = SyncWaiting()
        w.mark(film("older", true, 10)); w.mark(film("newer", true, 30)); w.mark(film("unmarked", false, 10))
        w.yieldMarks(mapOf("older" to theirs(true, 20), "newer" to theirs(true, 20), "unmarked" to theirs(false, 20)))
        assertEquals(listOf("newer"), w.all().marks.map { it.video })
    }

    @Test fun positionsFollowTheSameRule() {
        val w = SyncWaiting()
        w.place(place("stopped", 5, 10)); w.place(place("again", 5, 30)); w.place(place("both", 5, 10))
        w.takeAway(listOf("removed"), 10); w.takeAway(listOf("removedLater"), 30)
        w.yieldPlaces(
            mapOf(
                "stopped" to theirs(true, 20), "again" to theirs(true, 20), "both" to theirs(false, 20),
                "removed" to theirs(false, 20), "removedLater" to theirs(false, 20),
            ),
        )
        // Of two positions the account keeps the newest by itself.
        assertEquals(listOf("again", "both"), w.all().places.map { it.key })
        assertEquals(listOf("removedLater"), w.all().gone.map { it.key })
    }

    @Test fun theAccountsOlderWordDoesNotOverruleWhatWaits() {
        val w = SyncWaiting()
        w.mark(film("a", false, 10)); w.place(place("b", 5, 10)); w.takeAway(listOf("c"), 10)
        assertTrue(w.markWaits("a") && !w.markWaits("b"))
        assertTrue(w.placeWaits("b") && !w.placeWaits("a"))
        assertTrue(w.goneSince("c", "c", 9) && !w.goneSince("c", "c", 11))
    }

    @Test fun onlyAnAnswerThatCanNeverSucceedIsLetGo() {
        assertTrue(listOf(0, 401, 408, 429, 500, 503).all(SyncWaiting::mayStillBeTaken))
        assertFalse(listOf(400, 403, 404, 409, 422).any(SyncWaiting::mayStillBeTaken))
    }

    @Test fun theServersTimesAreRead() {
        assertEquals(1_798_129_156_856L, SyncWaiting.changedAt("2026-12-24T16:19:16.856123+00:00"))
        assertEquals(1_798_129_156_800L, SyncWaiting.changedAt("2026-12-24T18:19:16.8+02:00"))
        assertEquals(1_798_129_156_000L, SyncWaiting.changedAt("2026-12-24T16:19:16+00:00"))
        assertNull(SyncWaiting.changedAt(""))
    }
}
