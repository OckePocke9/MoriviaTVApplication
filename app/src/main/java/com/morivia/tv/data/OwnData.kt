package com.morivia.tv.data

/**
 * What a profile other than the first can keep for itself instead of using the first profile's (382), as add-ons
 * since 379. [key] is the account's name for it (profile_set_own_data, profile_data.kind); [file] is where this TV
 * keeps a profile's copy, the profile's id after it.
 */
enum class OwnData(val key: String, val file: String, val accountFlag: String) {
    PLUGINS("plugins", "morivia_plugins_", "uses_primary_plugins"),
    COLLECTIONS("collections", "morivia_collections_", "uses_primary_collections"),
    MEDIA("media_servers", "morivia_media_", "uses_primary_media_servers"),
    ;

    fun prefKey(profileId: String) = "own_${key}_$profileId"

    companion object {
        fun ofKey(key: String): OwnData? = entries.firstOrNull { it.key == key }

        /**
         * Whose copy a profile reads: its own when it keeps one, otherwise the first profile's. With no first profile
         * known yet, its own file.
         */
        fun owner(profileId: String, primaryId: String?, owns: Boolean): String =
            if (owns || primaryId == null || profileId == primaryId) profileId else primaryId

        /**
         * What a profile still reads from the first profile's lists (385: nothing is shared any more): whether its
         * add-ons, and which of the other kinds, get their own copy now. Nothing for the first profile itself.
         */
        fun sharedLeft(profileId: String, primaryId: String?, ownsAddons: Boolean, owns: (OwnData) -> Boolean): Pair<Boolean, List<OwnData>> =
            if (primaryId == null || profileId == primaryId) false to emptyList()
            else !ownsAddons to entries.filter { !owns(it) }
    }
}

/** A profile's own picture, a link set on morivia.app (382): only an https link of the account's length is drawn. */
object PictureLink {
    const val MAX_LENGTH = 1000

    fun acceptable(link: String): Boolean =
        link.length <= MAX_LENGTH && link.startsWith("https://", ignoreCase = true) && link.length > "https://".length &&
            link.none { it.isWhitespace() || it.isISOControl() }
}
