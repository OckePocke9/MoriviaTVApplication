package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 389: the services' titles into the Library, and Hours watched. */
class ImportTest {
    private fun film(id: String, at: Long?) = ServiceTitle(trackedTitle(id, true, id, 2000), at)
    private fun show(id: String, at: Long?) = ServiceTitle(trackedTitle(id, false, id, 2000), at)

    @Test
    fun aTitleOnSeveralServicesComesInOnceWithItsEarliestTime() {
        val trakt = ServiceLibrary(listOf(film("tt1", 5_000), show("tt2", 9_000)))
        val simkl = ServiceLibrary(listOf(film("tt1", 3_000), film("tt3", null)))
        val mdb = ServiceLibrary(listOf(show("tt2", null), film("tt1", null)))
        val plan = LibraryImport.plan(listOf(trakt, simkl, mdb), emptySet(), emptySet(), emptyList())
        assertEquals(listOf("movie:tt1", "series:tt2", "movie:tt3"), plan.map { LibraryImport.key(it.title) })
        assertEquals(3_000L, plan[0].addedAt)
        assertEquals(9_000L, plan[1].addedAt)
        // A film and a series with the same id are two titles.
        val both = LibraryImport.plan(listOf(ServiceLibrary(listOf(film("tt9", 1), show("tt9", 2)))), emptySet(), emptySet(), emptyList())
        assertEquals(2, both.size)
    }

    @Test
    fun undatedTitlesGoAfterEveryDatedOneAndNeverLookNew() {
        val plan = LibraryImport.plan(
            listOf(ServiceLibrary(listOf(film("tt1", null), film("tt2", 50_000), film("tt3", null)))),
            emptySet(), emptySet(), listOf(40_000L, 70_000L),
        )
        val byId = plan.associate { it.title.id to it.addedAt }
        assertTrue(byId.getValue("tt1") < 40_000L)
        assertTrue(byId.getValue("tt3") < byId.getValue("tt1"))
        assertTrue(byId.values.all { it < System.currentTimeMillis() - 86_400_000L })
        // Nothing dated anywhere: before the year 2000, still in the order they came.
        val none = LibraryImport.plan(listOf(ServiceLibrary(listOf(film("tt4", null), film("tt5", null)))), emptySet(), emptySet(), emptyList())
        assertTrue(none[0].addedAt < 946_684_800_000L && none[1].addedAt < none[0].addedAt)
    }

    @Test
    fun whatTheLibraryHasOrHadBroughtInIsLeftOut() {
        val read = ServiceLibrary(listOf(film("tt1", 1), film("tt2", 2), film("tt3", 3)))
        // tt1 is in the Library; tt2 was brought in once and taken out by the viewer: it stays out.
        val plan = LibraryImport.plan(listOf(read), setOf("movie:tt1"), setOf("movie:tt2"), listOf(10L))
        assertEquals(listOf("tt3"), plan.map { it.title.id })
        assertTrue(LibraryImport.plan(listOf(ServiceLibrary(emptyList())), emptySet(), emptySet(), emptyList()).isEmpty())
    }

    @Test
    fun bigReadsWithOverlapsComeInOnceEach() {
        val trakt = ServiceLibrary((1..3000).map { film("tt$it", it.toLong()) })
        val simkl = ServiceLibrary((2001..4000).map { film("tt$it", null) })
        val mdb = ServiceLibrary((3501..5000).map { show("tt$it", it.toLong()) } + (1..1500).map { film("tt$it", null) })
        val plan = LibraryImport.plan(listOf(trakt, simkl, mdb), emptySet(), emptySet(), emptyList())
        // 4000 films and 1500 series, each once.
        assertEquals(5500, plan.size)
        assertEquals(5500, plan.map { LibraryImport.key(it.title) }.toSet().size)
    }

    @Test
    fun aRemovalFromContinueWatchingIsKeptForOtherTvs() {
        val key = HoursTally.removedKey("tt0903747", 1_766_480_000_123)
        assertEquals("#cw:tt0903747:1766480000", key)
        assertEquals("tt0903747" to 1_766_480_000_000, HoursTally.removedOf(key))
        assertEquals(null, HoursTally.removedOf("#done:trakt"))
        assertEquals(null, HoursTally.markerService(key))
        assertTrue(!HoursTally.valid(key))
    }

    @Test
    fun aFullLibraryTakesWhatFitsInAFixedOrderNewestFirst() {
        val trakt = "trakt" to ServiceLibrary((1..2700).map { film("tt$it", it.toLong() * 1000) })
        val simkl = "simkl" to ServiceLibrary((2001..3850).map { film("tt$it", it.toLong() * 1000) })
        val mdb = "mdblist" to ServiceLibrary((5001..6500).map { show("tt$it", it.toLong() * 1000) })
        // 100 own titles already in the Library: room for 4,900.
        val own = (9001..9100).map { "movie:tt$it" }.toSet()
        val fit = LibraryImport.fit(listOf(trakt, simkl, mdb), own, emptySet(), List(100) { 1L }, LibraryImport.LIMIT - own.size)
        assertEquals(4900, fit.added.size)
        // All of Trakt, all of Simkl's own (1,150), then MDBList's newest 1,050; its 450 oldest left out.
        assertEquals(450, fit.leftOut.size)
        assertTrue(fit.leftOut.values.all { it == "mdblist" })
        assertTrue("series:tt5001" in fit.leftOut && "series:tt6500" !in fit.leftOut)
        assertEquals(4900 + 450, (fit.added.map { LibraryImport.key(it.title) } + fit.leftOut.keys).toSet().size)
        // No room at all: nothing comes in, everything is counted.
        val none = LibraryImport.fit(listOf(trakt), emptySet(), emptySet(), emptyList(), 0)
        assertTrue(none.added.isEmpty())
        assertEquals(2700, none.leftOut.size)
    }

    @Test
    fun hoursCountEachKeyOnceAndOnlyWithAKnownLength() {
        val t = HoursTally()
        t.addStart(mapOf("tt1" to 120, "tt2:1:1" to 45, "tt2:1:2" to null))
        assertEquals(165L, t.totalMinutes())
        // The same keys from another service count no more; an unknown length is filled.
        t.addStart(mapOf("tt1" to 130, "tt2:1:2" to 44, "tt3" to null))
        assertEquals(209L, t.totalMinutes())
        assertEquals(listOf("tt3"), t.waiting())
        // A length once known is never changed.
        assertFalse(t.fill("tt1", 999))
        assertTrue(t.fill("tt3", 91))
        assertEquals(300L, t.totalMinutes())
        assertEquals(5, t.hours())
        // Played again to the end: still once.
        assertFalse(t.played("tt1", 120))
        assertTrue(t.played("tt4", 60))
        assertEquals(6, t.hours())
        // Lengths outside what the account keeps are not used.
        t.addStart(mapOf("tt5" to 0, "tt6" to 7000))
        assertEquals(listOf("tt5", "tt6"), t.waiting().sorted())
    }

    @Test
    fun keysPlacedOnTheAccountWithoutLengthAreMergedAndFilledOnce() {
        // The account holds keys no TV wrote, all without length, and no marker.
        val server = mapOf("tt1" to null, "tt2:1:1" to null, "tt7" to null)
        val t = HoursTally()
        t.mergeServer(server)
        assertEquals(0L, t.totalMinutes())
        assertTrue(t.unsent.isEmpty())
        // This TV still counts its own services: tt1 is on both, and counts once.
        t.addStart(mapOf("tt1" to 100, "tt8" to 50))
        assertEquals(150L, t.totalMinutes())
        assertEquals(setOf("tt1", "tt8"), t.unsent)
        t.fill("tt7", 90)
        t.fill("tt2:1:1", 30)
        assertEquals(270L, t.totalMinutes())
        assertTrue(t.waiting().isEmpty())
    }

    @Test
    fun aSecondTvTakesTheAccountsLengthsAndSendsOnlyWhatItAdds() {
        val second = HoursTally()
        second.minutes["tt1"] = null
        second.minutes["tt9"] = 40
        second.mergeServer(mapOf("tt1" to 100, "tt2" to null))
        assertEquals(100, second.minutes["tt1"])
        assertNull(second.minutes["tt2"])
        // Only what the account lacks goes up.
        assertEquals(setOf("tt9"), second.unsent)
        // A length this TV knows that the account does not, goes up too.
        second.fill("tt2", 30)
        assertTrue("tt2" in second.unsent)
    }

    @Test
    fun markersAreNeverTitlesAndKeysAreRead() {
        assertEquals("trakt", HoursTally.markerService(HoursTally.marker("trakt")))
        assertNull(HoursTally.markerService("movie:tt1"))
        assertFalse(HoursTally.valid("#done:trakt"))
        assertFalse(HoursTally.valid("x".repeat(81)))
        assertEquals("tt2" to true, HoursTally.titleOf("tt2:3:4"))
        assertEquals("tt2" to false, HoursTally.titleOf("tt2"))
        assertEquals("kitsu:12" to true, HoursTally.titleOf("kitsu:12:1:5"))
    }

    @Test
    fun theTallyIsKeptWhole() {
        val t = HoursTally()
        t.addStart(mapOf("tt1" to 10, "tt2" to null))
        t.counted += "trakt"
        t.markersUnsent += "trakt"
        t.importedUnsent += "movie:tt1"
        t.full = true
        val back = HoursTally.fromJson(t.toJson())
        assertEquals(t.minutes, back.minutes)
        assertEquals(t.unsent, back.unsent)
        assertEquals(t.counted, back.counted)
        assertEquals(t.markersUnsent, back.markersUnsent)
        assertEquals(t.importedUnsent, back.importedUnsent)
        assertTrue(back.full)
        assertTrue(HoursTally.fromJson("not json").minutes.isEmpty())
    }
}
