package com.morivia.tv.data

import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/**
 * When each document the account keeps last changed on this TV ("changed"), and which copy this TV and the account
 * last agreed on ("seen") (395). A change always counts as later than what was agreed, also on a TV whose clock is
 * behind the account's, and one made while the document was on its way is not taken for sent.
 */
internal class SyncMarks(
    private val kept: SharedPreferences,
    private val changedPrefix: String,
    private val seenPrefix: String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** What was sent and has no answer yet: the copy itself, and [changedAt] as it was before its values were read. */
    private class OnWay(val copy: String, val readAt: Long)

    private val onWay = HashMap<String, OnWay>()

    fun changedAt(document: String): Long = kept.getLong(changedPrefix + document, 0L)

    fun seenAt(document: String): Long = kept.getLong(seenPrefix + document, 0L)

    /** Whether anything was changed here that the account does not have yet, of those documents that [count]. */
    fun unsent(count: (String) -> Boolean = { true }): Boolean = kept.all.any { (key, at) ->
        key.startsWith(changedPrefix) && at is Long && key.removePrefix(changedPrefix).let { at > seenAt(it) && count(it) }
    }

    /** [document] was changed here just now. */
    @Synchronized
    fun changed(document: String) {
        val at = maxOf(now(), seenAt(document) + 1, changedAt(document) + 1)
        kept.edit { putLong(changedPrefix + document, at) }
    }

    /** The account's copy of [document], from [at], is on this TV now. */
    @Synchronized
    fun taken(document: String, at: Long) = kept.edit { putLong(seenPrefix + document, at).putLong(changedPrefix + document, at) }

    /** [copy] of [document] goes up now. [readAt] is [changedAt] as it was before the values were read. */
    @Synchronized
    fun sending(document: String, copy: JSONObject, readAt: Long) {
        onWay[document] = OnWay(sameForm(copy), readAt)
    }

    /**
     * The account keeps what was sent of [document] from [at]. When [changedAt] has moved since the values were read,
     * something was changed on the way and still has to go up. After [forget] or [forgetAll] nothing is agreed.
     */
    @Synchronized
    fun sent(document: String, at: Long) {
        val copy = onWay.remove(document) ?: return
        val current = changedAt(document)
        val changed = if (current == copy.readAt) at else maxOf(current, at + 1)
        kept.edit { putLong(seenPrefix + document, at).putLong(changedPrefix + document, changed) }
    }

    /**
     * The account was asked and holds [theirs] of [document], from [at]. When that is what this TV sent and never
     * heard back about (the call was given up, or its answer was lost), it is this TV's own copy, not another
     * device's newer one.
     */
    @Synchronized
    fun found(document: String, theirs: JSONObject?, at: Long) {
        if (theirs != null && onWay[document]?.copy == sameForm(theirs)) sent(document, at)
    }

    /** The time a copy sent now is given, for the documents whose time the TV sets: later than the one it replaces. */
    fun sendTime(readAt: Long, theirAt: Long): Long = maxOf(if (readAt > 0) readAt else now(), theirAt + 1)

    @Synchronized
    fun forget(document: String) {
        onWay.remove(document)
        kept.edit { remove(changedPrefix + document).remove(seenPrefix + document) }
    }

    /** Nothing is agreed any more: the first sync after a sign-in takes the account's copies. */
    @Synchronized
    fun forgetAll() {
        onWay.clear()
        kept.edit { kept.all.keys.filter { it.startsWith(changedPrefix) || it.startsWith(seenPrefix) }.forEach { remove(it) } }
    }
}

/** A document as text with its names in order: the account gives them back in an order of its own. */
internal fun sameForm(value: Any?): String = when (value) {
    is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + sameForm(value.opt(it)) }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { sameForm(value.opt(it)) }
    is String -> JSONObject.quote(value)
    is Number -> JSONObject.numberToString(value)
    else -> value.toString()
}
