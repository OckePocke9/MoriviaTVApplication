package com.morivia.tv.data

import com.morivia.tv.Screen
import com.morivia.tv.data.PressedCard.Step
import org.junit.Assert.assertEquals
import org.junit.Test

/** Build 395: a title pressed in the TV's home row opens once, for its own profile, and never later by itself. */
class PressedCardTest {
    private fun step(screen: Screen, active: String? = "a", known: Boolean = true, locked: Boolean = false, card: String? = "a") =
        PressedCard.step(screen, card, active, known, locked)

    @Test fun itWaitsWhileTheAppOpens() = assertEquals(Step.Wait, step(Screen.Loading, active = null))

    @Test fun anUnlockedProfileIsEnteredAndALockedOneAsksFirst() {
        assertEquals(Step.EnterItsProfile, step(Screen.WhoIsWatching, active = null))
        assertEquals(Step.Wait, step(Screen.WhoIsWatching, active = null, locked = true))
    }

    @Test fun itsOwnProfileOpensIt() {
        assertEquals(Step.Open, step(Screen.Main))
        assertEquals(Step.Open, step(Screen.Main, locked = true))
    }

    @Test fun anotherProfileChosenInsteadEndsIt() = assertEquals(Step.Forget, step(Screen.Main, active = "b", locked = true))

    @Test fun aCardOfAProfileThatIsGoneStillOpensItsTitle() {
        assertEquals(Step.Wait, step(Screen.WhoIsWatching, active = null, known = false))
        assertEquals(Step.Open, step(Screen.Main, active = "b", known = false))
        assertEquals(Step.Open, step(Screen.Main, card = null, known = false))
    }

    @Test fun signedOutOrInTheEditorItIsOver() {
        for (other in listOf(Screen.SignInMenu, Screen.SignInQr, Screen.SignUpQr, Screen.SignInEmail(false), Screen.ProfileEditor(null))) {
            assertEquals(Step.Forget, step(other, active = null))
        }
    }
}
