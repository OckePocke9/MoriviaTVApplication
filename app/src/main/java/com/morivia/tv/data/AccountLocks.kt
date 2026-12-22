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
}
