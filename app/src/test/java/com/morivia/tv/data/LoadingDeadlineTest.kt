package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** The loading screen's one deadline (388): the waits share what is left of five seconds, less the run to the end. */
class LoadingDeadlineTest {
    @Test fun theWaitsShareWhatIsLeft() {
        assertEquals(LoadingDeadline.MS - LoadingDeadline.OUT_MS, LoadingDeadline.left(1_000L, 1_000L))
        assertEquals(1_000L, LoadingDeadline.left(1_000L, 3_500L))
    }

    @Test fun nothingIsWaitedForOncePast() {
        assertEquals(0L, LoadingDeadline.left(1_000L, 5_000L))
        assertEquals(0L, LoadingDeadline.left(1_000L, 60_000L))
    }

    @Test fun withoutALoadingScreenTheOldCapHolds() {
        assertEquals(FirstEntry.HOME_READY_MS, LoadingDeadline.left(0L, 123_456L))
    }
}

class LoadingDeadlineAppStartTest {
    @Test fun aFreshAppCountsFromItsStart() {
        assertEquals(1_000L, LoadingDeadline.appStart(1_000L, 1_400L))
    }

    @Test fun anAppRunningAlreadyCountsFromNow() {
        assertEquals(50_000L, LoadingDeadline.appStart(1_000L, 50_000L))
        assertEquals(2_000L, LoadingDeadline.appStart(0L, 2_000L))
    }
}
