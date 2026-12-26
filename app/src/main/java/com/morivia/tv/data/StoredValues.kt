package com.morivia.tv.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * A settings file that can always be read (395). What a profile has chosen comes from the account, where another
 * program may have written a value of another kind than this app keeps; Android then stops the app at the reading. Here
 * a number of another size is taken as the number it is, and everything else that does not fit counts as not chosen.
 * What is kept is left as it is, so nothing goes back to the account because of it.
 */
internal class StoredValues(private val kept: SharedPreferences) : SharedPreferences by kept {
    override fun getString(key: String?, defValue: String?): String? = fitting(defValue) { kept.getString(key, defValue) }

    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        fitting(defValues) { kept.getStringSet(key, defValues) }

    override fun getBoolean(key: String?, defValue: Boolean): Boolean = fitting(defValue) { kept.getBoolean(key, defValue) }

    override fun getInt(key: String?, defValue: Int): Int =
        fitting(null) { kept.getInt(key, defValue) } ?: number(key)?.let(::wholeInt) ?: defValue

    override fun getLong(key: String?, defValue: Long): Long =
        fitting(null) { kept.getLong(key, defValue) } ?: number(key)?.toLong() ?: defValue

    override fun getFloat(key: String?, defValue: Float): Float =
        (fitting(null) { kept.getFloat(key, defValue) } ?: number(key)?.toFloat())?.takeIf { it.isFinite() } ?: defValue

    private inline fun <T> fitting(otherwise: T, read: () -> T): T = try { read() } catch (_: ClassCastException) { otherwise }

    /** The value when it is a number of any size, else nothing. */
    private fun number(key: String?): Number? = (kept.all[key] as? Number)?.takeIf { it.toDouble().isFinite() }
}

/** The settings file [name], read so that no value in it can stop the app. */
internal fun Context.stored(name: String): SharedPreferences = StoredValues(getSharedPreferences(name, Context.MODE_PRIVATE))

/** [number] as an Int; one too large for it is the largest there is. */
private fun wholeInt(number: Number): Int = number.toLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

/**
 * One value in the account's form, `{"t": kind, "v": value}`, or null when the two do not belong together: such a value
 * counts as not chosen instead of becoming 0, "null" or an empty list.
 */
internal fun typedValue(typed: JSONObject): Any? {
    val value = typed.opt("v")
    return when (typed.optString("t")) {
        "b" -> value as? Boolean ?: (value as? String)?.toBooleanStrictOrNull()
        "i" -> numberIn(value)?.let(::wholeInt)
        "l" -> numberIn(value)?.toLong()
        "f" -> numberIn(value)?.toFloat()?.takeIf { it.isFinite() }
        "s" -> value as? String ?: (value as? Number)?.toString() ?: (value as? Boolean)?.toString()
        "ss" -> (value as? JSONArray)?.let { list -> (0 until list.length()).mapNotNull { list.opt(it) as? String }.toSet() }
        else -> null
    }
}

private fun numberIn(value: Any?): Number? = when (value) {
    is Number -> value
    is String -> value.toLongOrNull() ?: value.toDoubleOrNull()
    else -> null
}?.takeIf { it.toDouble().isFinite() }
