package com.morivia.tv.data

/**
 * Profiles deleted on this TV whose removal the account has not taken yet (offline, or the call failed). Kept by the
 * account's profile number until the account has them gone, so the next fetch never brings such a profile back and
 * every fetch tries the removal again (380).
 */
object PendingDeletes {
    /** The stored form: the numbers, comma separated. */
    fun decode(raw: String?): Set<Int> =
        raw.orEmpty().split(',').mapNotNull { it.trim().toIntOrNull()?.takeIf { n -> n > 0 } }.toSet()

    fun encode(numbers: Set<Int>): String = numbers.filter { it > 0 }.sorted().joinToString(",")

    /** A removal asked for: the number waits until the account answers. */
    fun added(pending: Set<Int>, number: Int): Set<Int> = if (number > 0) pending + number else pending

    /** What the account answered: taken (or already gone) clears the number; a failure keeps it for the next try. */
    fun answered(pending: Set<Int>, number: Int, done: Boolean): Set<Int> = if (done) pending - number else pending

    /** The account's profile rows without those still being removed from this TV: none of them comes back here. */
    fun <T> withoutPending(rows: List<T>, pending: Set<Int>, number: (T) -> Int): List<T> =
        if (pending.isEmpty()) rows else rows.filter { number(it) !in pending }
}
