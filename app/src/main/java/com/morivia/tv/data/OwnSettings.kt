package com.morivia.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Settings of each profile's own (379): every profile reads and writes its own settings file. Until 383 the first time
 * a profile other than the first one was opened its file started as a copy of the first profile's; since 383 a new
 * profile starts with its own (default) settings, and Copy settings copies another profile's on request. The API keys and the Live TV sources are not copied: the keys follow
 * each integration's own-login choice, and every profile's Live TV sources stay in the first profile's file as before.
 */
object OwnSettings {
    private const val META = "morivia_settings_meta"
    private const val PREFIX = "morivia_settings_"

    /** The keys of a settings file that are API keys, kept apart by the own-login choice. */
    val KEY_ENTRIES = setOf("anime_skip_id", "introdb_key", "poster_pattern")

    /** Gives [profileId] its own settings, a copy of [firstId]'s, unless it has them already. */
    fun ensure(context: Context, profileId: String, firstId: String?) {
        val meta = context.getSharedPreferences(META, Context.MODE_PRIVATE)
        if (meta.getBoolean(profileId, false)) return
        // Since 383 a new profile starts with settings of its own; Copy settings copies on request.
        if (firstId != null && firstId != profileId && !meta.getBoolean(COPIES_CLOSED, false)) {
            val first = context.getSharedPreferences(PREFIX + firstId, Context.MODE_PRIVATE).all
            val target = context.getSharedPreferences(PREFIX + profileId, Context.MODE_PRIVATE)
            write(target, copied(first, target.all))
        }
        meta.edit { putBoolean(profileId, true) }
    }

    /**
     * Once, at the first start of 383: the profiles already here get their copy of the first profile's settings if
     * they had none yet, as before; profiles made or arriving after that start with settings of their own.
     */
    fun closeCopies(context: Context, profileIds: Collection<String>, firstId: String?) {
        val meta = context.getSharedPreferences(META, Context.MODE_PRIVATE)
        if (meta.getBoolean(COPIES_CLOSED, false)) return
        profileIds.forEach { ensure(context, it, firstId) }
        meta.edit { putBoolean(COPIES_CLOSED, true) }
    }

    private const val COPIES_CLOSED = "@copies_closed_383"

    /**
     * Settings Copy settings leaves as [to] has them (391): the order and hiding of the Home catalogs, and the
     * playback settings that follow the TV and what it is connected to (player, sound, picture, buffer).
     */
    val KEPT_ON_COPY = setOf(
        "catalog_order", "hidden_catalogs",
        "player", "anime_player", "mpv_on_fail", "mpv_decoding", "ass_into_video", "ass_styles",
        "audio_decoders", "downmix", "max_channels", "mix_keep_volume", "mix_lfe", "mix_center", "tunneling",
        "dolby_passthrough", "volume_boost", "night_level", "delay_per_output", "audio_delay",
        "dv5_convert", "dolby_vision", "no_dolby", "drop_hdr10_plus", "match_frame_rate", "match_resolution",
        "external_skip_times", "buffer_ahead", "buffer_start", "buffer_memory", "buffer_disk", "buffer_connections",
        "buffer_chunk", "long_buffer", "trailer_4k",
    )

    /** Whether Copy settings leaves [key] as the target has it; a sound delay of each output too. */
    fun keptOnCopy(key: String): Boolean = key in KEPT_ON_COPY || key.startsWith("audio_delay_")

    /** Copies the settings of [from] to [to], keeping [to]'s own API keys and [KEPT_ON_COPY] (Edit profile > Copy settings). */
    fun copy(context: Context, from: String, to: String) {
        if (from == to) return
        val source = context.getSharedPreferences(PREFIX + from, Context.MODE_PRIVATE).all
        val target = context.getSharedPreferences(PREFIX + to, Context.MODE_PRIVATE)
        write(target, copied(source, target.all, ::keptOnCopy))
        context.getSharedPreferences(META, Context.MODE_PRIVATE).edit { putBoolean(to, true) }
    }

    /** A deleted profile's mark goes with it, so a later profile with the same id starts from a copy again. */
    fun forget(context: Context, profileId: String) {
        context.getSharedPreferences(META, Context.MODE_PRIVATE).edit { remove(profileId) }
    }

    /**
     * What a profile's settings file holds after a copy: every setting of [source] but its API keys and Live TV
     * sources, plus the API keys and Live TV sources [target] had. What [kept] names stays as [target] had it too.
     */
    fun copied(source: Map<String, *>, target: Map<String, *>, kept: (String) -> Boolean = { false }): Map<String, Any?> {
        fun apart(key: String) = key in KEY_ENTRIES || key.startsWith("live_") || kept(key)
        val result = LinkedHashMap<String, Any?>()
        source.forEach { (key, value) -> if (!apart(key)) result[key] = value }
        target.forEach { (key, value) -> if (apart(key)) result[key] = value }
        return result
    }

    private fun write(target: SharedPreferences, values: Map<String, Any?>) {
        target.edit {
            clear()
            values.forEach { (key, value) ->
                @Suppress("UNCHECKED_CAST")
                when (value) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                    is Set<*> -> putStringSet(key, value as Set<String>)
                }
            }
        }
    }
}
