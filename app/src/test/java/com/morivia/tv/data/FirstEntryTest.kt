package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 385: each profile's first-time pages, the 384 update, the Total line, the loading screen's limit, own lists. */
class FirstEntryTest {
    @Test
    fun everyProfileHasItsFirstTimeOnceUntilTheNextSignIn() {
        var done = emptySet<String>()
        assertTrue(FirstEntry.pending("a", done))
        assertTrue(FirstEntry.pending("b", done))
        done = done + "a"
        assertFalse(FirstEntry.pending("a", done))
        // Another profile still has its own first time; one made later too.
        assertTrue(FirstEntry.pending("b", done))
        assertTrue(FirstEntry.pending("new", done))
        // After a sign-in every profile has it again.
        done = emptySet()
        assertTrue(FirstEntry.pending("a", done))
        assertFalse(FirstEntry.pending(null, done))
    }

    @Test
    fun theUpdateFrom384MarksProfilesWithAChoiceAsDone() {
        val done = FirstEntry.seeded(asking = false, withChoice = listOf("a", "b"), done = emptySet())
        assertEquals(setOf("a", "b"), done)
        // A profile without a choice, and one made later, still have their first time.
        assertTrue(FirstEntry.pending("c", done))
        // A question still to come after a sign-in before the update still comes.
        assertEquals(emptySet<String>(), FirstEntry.seeded(asking = true, withChoice = listOf("a"), done = emptySet()))
    }

    @Test
    fun onlyAnUntouchedGuestLeavesByTheStartMenu() {
        val made = Profile("a", "Profile 1", com.morivia.tv.design.MoriviaTheme.ORIGINAL)
        val nothing: (String) -> Boolean = { false }
        assertTrue(FirstEntry.untouchedGuest(listOf(made), made, nothing))
        // Something saved, renamed, locked, another one beside it, or made in an earlier visit: Who's watching.
        assertFalse(FirstEntry.untouchedGuest(listOf(made), made) { true })
        assertFalse(FirstEntry.untouchedGuest(listOf(made.copy(name = "Me")), made, nothing))
        assertFalse(FirstEntry.untouchedGuest(listOf(made.withPin("1234")), made, nothing))
        assertFalse(FirstEntry.untouchedGuest(listOf(made, made.copy(id = "b")), made, nothing))
        assertFalse(FirstEntry.untouchedGuest(listOf(made), null, nothing))
        assertFalse(FirstEntry.untouchedGuest(emptyList(), null, nothing))
    }

    @Test
    fun numbersOnlyWithAnAccountAndOnlyTheFirstTime() {
        assertTrue(FirstEntry.showsNumbers(account = true, firstTime = true))
        assertFalse(FirstEntry.showsNumbers(account = false, firstTime = true))
        assertFalse(FirstEntry.showsNumbers(account = true, firstTime = false))
    }

    @Test
    fun countsForTheEnteredProfileOrZerosOrDashes() {
        val c = AccountSync.ProfileCounts(3, 1, 7, 2, 40)
        val overview = mapOf("a" to c)
        assertEquals(c, FirstEntry.countsFor(overview, "a"))
        // The account answered but has nothing for this profile yet: zeros.
        assertEquals(FirstEntry.ZERO, FirstEntry.countsFor(overview, "b"))
        // The account could not be asked: nothing, so the dashes stay.
        assertNull(FirstEntry.countsFor(null, "a"))
    }

    @Test
    fun totalSumsEveryProfile() {
        val total = FirstEntry.total(listOf(AccountSync.ProfileCounts(3, 1, 7, 2, 40), AccountSync.ProfileCounts(2, 0, 5, 1, 10), FirstEntry.ZERO))
        assertEquals(AccountSync.ProfileCounts(5, 1, 12, 3, 50), total)
        assertEquals(FirstEntry.ZERO, FirstEntry.total(emptyList()))
    }

    @Test
    fun theLoadingScreenWaitsAtMostFiveSeconds() {
        assertEquals(5_000L, FirstEntry.HOME_READY_MS)
        // The first entry's wait for the account's add-ons still fits inside it.
        assertTrue(AddonWait.FIRST_ENTRY_MS < FirstEntry.HOME_READY_MS)
    }

    @Test
    fun aProfileStillUsingTheFirstOnesListsGetsItsOwnCopyOfEach() {
        val (addons, kinds) = OwnData.sharedLeft("p2", "p1", ownsAddons = false) { it == OwnData.MEDIA }
        assertTrue(addons)
        assertEquals(listOf(OwnData.PLUGINS, OwnData.COLLECTIONS), kinds)
        // Already its own: nothing is copied (so a copy is made once only).
        val (none, noKinds) = OwnData.sharedLeft("p2", "p1", ownsAddons = true) { true }
        assertFalse(none)
        assertEquals(emptyList<OwnData>(), noKinds)
        // The first profile's lists are its own by definition.
        assertEquals(false to emptyList<OwnData>(), OwnData.sharedLeft("p1", "p1", ownsAddons = false) { false })
    }

    @Test
    fun hoursWatchedShowsZeroOnlyWhenTrulyNothingIsLeftToCount() {
        // Nothing watched anywhere, no service, the account has answered: 0, not a dash.
        assertEquals(0, FirstEntry.hoursShown(counted = null, accountWatched = 0, watchedHere = 0, anyService = false))
        // The account has not answered yet: a dash.
        assertNull(FirstEntry.hoursShown(counted = null, accountWatched = null, watchedHere = 0, anyService = false))
        // A service is connected, or something is watched there or here, and it is not counted yet: a dash.
        assertNull(FirstEntry.hoursShown(counted = null, accountWatched = 0, watchedHere = 0, anyService = true))
        assertNull(FirstEntry.hoursShown(counted = null, accountWatched = 3, watchedHere = 0, anyService = false))
        assertNull(FirstEntry.hoursShown(counted = null, accountWatched = 0, watchedHere = 2, anyService = false))
        // Hours counted on this TV always win.
        assertEquals(12, FirstEntry.hoursShown(counted = 12, accountWatched = null, watchedHere = 0, anyService = true))
        assertEquals(0, FirstEntry.hoursShown(counted = 0, accountWatched = 5, watchedHere = 5, anyService = true))
    }
}
