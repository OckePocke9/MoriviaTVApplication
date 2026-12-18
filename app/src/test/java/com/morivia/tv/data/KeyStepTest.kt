package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyStepTest {
    private val key = "hash-of-key"

    @Test
    fun signInWithNoKeyHereAndOneOnTheAccountTakesTheAccountsKey() {
        // Just signed in: nothing agreed yet, nothing here, a row on the account. Never a removal there.
        val step = keyStep(localHash = "", agreed = "", agreedAt = 0L, agreedIndex = -1, remote = RemoteKey(0, 1_000L), fallback = false)
        assertEquals(KeyStep.FollowAccount, step)
    }

    @Test
    fun aKeyMissingHereWithNothingAgreedNeverRemovesTheAccountsKey() {
        // The row is the one last seen (same time and row), yet nothing was agreed in this session: nothing happens.
        val step = keyStep(localHash = "", agreed = "", agreedAt = 0L, agreedIndex = 0, remote = RemoteKey(0, 0L), fallback = false)
        assertEquals(KeyStep.Nothing, step)
    }

    @Test
    fun aKeyClearedHereByTheViewerIsRemovedOnTheAccount() {
        // Agreed on in this session, the row unchanged since, the key cleared here: the account follows.
        val step = keyStep(localHash = "", agreed = key, agreedAt = 1_000L, agreedIndex = 0, remote = RemoteKey(0, 1_000L), fallback = false)
        assertEquals(KeyStep.RemoveOnAccount, step)
    }

    @Test
    fun aKeyTypedHereIsSent() {
        val step = keyStep(localHash = "new", agreed = key, agreedAt = 1_000L, agreedIndex = 0, remote = RemoteKey(0, 1_000L), fallback = false)
        assertEquals(KeyStep.Send, step)
    }

    @Test
    fun aKeyChangedOnTheSiteIsTakenHere() {
        val step = keyStep(localHash = key, agreed = key, agreedAt = 1_000L, agreedIndex = 0, remote = RemoteKey(0, 2_000L), fallback = false)
        assertEquals(KeyStep.FollowAccount, step)
    }

    @Test
    fun aRowTakenAwayOnTheSiteClearsTheKeyHere() {
        val step = keyStep(localHash = key, agreed = key, agreedAt = 1_000L, agreedIndex = 0, remote = null, fallback = false)
        assertEquals(KeyStep.ClearHere, step)
    }

    @Test
    fun nothingChangedDoesNothing() {
        val step = keyStep(localHash = key, agreed = key, agreedAt = 1_000L, agreedIndex = 0, remote = RemoteKey(0, 1_000L), fallback = false)
        assertEquals(KeyStep.Nothing, step)
    }
}
