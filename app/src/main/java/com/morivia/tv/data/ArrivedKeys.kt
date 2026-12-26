package com.morivia.tv.data

/**
 * A profile that arrives from the account starts with API keys of its own, all empty, as one made in the editor
 * does (391). The profiles on this TV at the first start of 391 are recorded then and left exactly as they are.
 */
object ArrivedKeys {
    /** Whether profile [id] is still to get its own empty keys: once, and never the first profile. */
    fun needsOwnKeys(id: String, primaryId: String?, recorded: Boolean, known: Set<String>): Boolean =
        recorded && id != primaryId && id !in known

    /** The profiles known after the first start of 391: those already here. */
    fun firstRecord(alreadyRecorded: Boolean, known: Set<String>, here: Collection<String>): Set<String> =
        if (alreadyRecorded) known else known + here
}
