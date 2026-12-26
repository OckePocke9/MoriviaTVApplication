package com.morivia.tv.data

/** The short confirmations after a profile is saved (382): what was done, in this order. */
object ProfileNotices {
    enum class Notice { PIN_SAVED, PIN_CHANGED, PIN_REMOVED, SETTINGS_COPIED, KEYS_COPIED, NO_KEYS_MISSING }

    /** [keysMissingNone]: Copy API keys was chosen but [to] had every key already (391), so none was filled in. */
    fun afterSave(pinSet: Boolean, wasLocked: Boolean, pinRemoved: Boolean, settingsCopied: Boolean, keysCopied: Boolean, keysMissingNone: Boolean = false): List<Notice> =
        buildList {
            when {
                pinSet -> add(if (wasLocked) Notice.PIN_CHANGED else Notice.PIN_SAVED)
                pinRemoved -> add(Notice.PIN_REMOVED)
            }
            if (settingsCopied) add(Notice.SETTINGS_COPIED)
            if (keysCopied) add(Notice.KEYS_COPIED) else if (keysMissingNone) add(Notice.NO_KEYS_MISSING)
        }
}
