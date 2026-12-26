package com.morivia.tv.data

/**
 * Whether a profile here follows the account's PIN lock as the profiles are read (381). A PIN chosen or taken away on
 * this TV and not yet answered by the account is left as this TV has it: read before the account took the change,
 * the old lock would come back for a moment and go again (Remove PIN lock flashed the lock badge twice).
 */
object AccountLocks {
    /** The profile's account lock after a read: true or false to change it, null to leave it as it is. */
    fun follow(lockedHere: Boolean, lockedOnAccount: Boolean, changing: Boolean): Boolean? = when {
        changing -> null
        lockedOnAccount && !lockedHere -> true
        !lockedOnAccount && lockedHere -> false
        else -> null
    }

    /** Whether a PIN call that failed with [e] may have been carried out all the same: no answer came, or not the server's own (395). */
    fun answerLost(e: Exception): Boolean = e is java.io.IOException || (e is AccountException && (e.code == 408 || e.code >= 500))

    /** Whether a first PIN chosen here meets one that was set elsewhere meanwhile: that one is asked for before (395). */
    fun lockedMeanwhile(pin: String?, current: String?, lockedOnAccount: Boolean): Boolean = pin != null && current == null && lockedOnAccount

    /** Whether only the new PIN itself can tell that a change was taken: the profile was locked before and still is to be. */
    fun asksNewPin(pin: String?, lockedBefore: Boolean): Boolean = pin != null && lockedBefore
}
