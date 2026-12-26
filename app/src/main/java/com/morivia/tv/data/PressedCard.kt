package com.morivia.tv.data

import com.morivia.tv.Screen

/**
 * What becomes of a title pressed in the TV's own home row (395). The press is for the profile the card belongs to, and
 * for this once: it waits while the app opens and while Who's watching asks for that profile's PIN, and is over as soon
 * as the viewer goes another way.
 */
internal object PressedCard {
    enum class Step { Wait, EnterItsProfile, Open, Forget }

    /** [card]: the profile the card belongs to, [known] when this TV has it; [active]: the profile in use. */
    fun step(screen: Screen, card: String?, active: String?, known: Boolean, locked: Boolean): Step = when (screen) {
        Screen.Loading -> Step.Wait
        Screen.WhoIsWatching -> if (known && !locked) Step.EnterItsProfile else Step.Wait
        // A card left from a profile that is gone still opens its title; one of another viewer's here does not.
        Screen.Main -> if (card == active || !known) Step.Open else Step.Forget
        else -> Step.Forget
    }
}
