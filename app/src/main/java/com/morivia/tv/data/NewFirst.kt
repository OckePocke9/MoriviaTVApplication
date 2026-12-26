package com.morivia.tv.data

/**
 * A profile made here that becomes the account's first one (395). The account keeps its first profile's settings,
 * plugins, Collections and media servers in rows of the account itself, and those stay when the last profile is
 * deleted. A profile just made starts with its own, empty things instead: once the account holds it, and it alone, its
 * copies take the place of what lies there ([SharedSync]).
 *
 * Written down before the profile goes up ([sent]: its name, theme and picture as they were sent), so an app closed or a
 * net gone in between changes nothing: the next fetch sees on the account whether the profile got there.
 */
internal data class NewFirst(val profileId: String, val number: Int, val taken: Boolean, val sent: String) {

    fun text(): String = listOf(profileId, number.toString(), if (taken) TAKEN else ASKED, sent).joinToString("|")

    /** What the account's profiles say about it. */
    enum class Answer {
        /** Not there: it goes up again. */
        MISSING,
        /** The only profile there, and as this TV sent it. */
        OURS,
        /** As this TV would have sent it, but there before: perhaps another device's. It is this profile now; nothing of it is replaced. */
        ALIKE,
        /** Another device's profile has its number, or the account has others too: what lies there is not touched. */
        NOT_OURS,
    }

    /**
     * [onAccount] is every profile there but those this TV is removing, by number, each as [sent] is written. [wasThere]:
     * the account took nothing, since it had a profile with this number already.
     */
    fun answer(onAccount: Map<Int, String>, wasThere: Boolean = false): Answer {
        val same = onAccount.keys == setOf(number) && onAccount[number] == sent
        return when {
            wasThere -> if (same) Answer.ALIKE else Answer.NOT_OURS
            onAccount.isEmpty() -> Answer.MISSING
            same -> Answer.OURS
            else -> Answer.NOT_OURS
        }
    }

    companion object {
        private const val ASKED = "asked"
        private const val TAKEN = "taken"

        fun of(text: String?): NewFirst? {
            val parts = text?.split("|", limit = 4)?.takeIf { it.size == 4 } ?: return null
            val number = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
            if (parts[0].isEmpty() || parts[2] != ASKED && parts[2] != TAKEN) return null
            return NewFirst(parts[0], number, parts[2] == TAKEN, parts[3])
        }

        /**
         * Whether a profile the account never had becomes its first one when it goes up now: it is first here ([first])
         * and the account has no profile but those this TV is removing.
         */
        fun becomes(first: Boolean, onAccount: Collection<Int>, removing: Set<Int>): Boolean =
            first && onAccount.all { it in removing }
    }
}
