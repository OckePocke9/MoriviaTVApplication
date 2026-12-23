package com.morivia.tv.data

/**
 * The version row in Settings > About (387): a viewer sees only the version, such as "0.1". Five presses of OK in a row
 * on that row show the build number beside it on this TV ("0.1 by 387"), and five more hide it again. Presses one to
 * four change nothing at all, and the count starts again when focus leaves the row. For the owner and the developer.
 */
class VersionPresses(private val needed: Int = NEEDED) {
    private var count = 0

    /** One press of OK on the row: true on the press that turns the build number on or off. */
    fun press(): Boolean {
        count++
        if (count < needed) return false
        count = 0
        return true
    }

    /** Focus left the row: the presses made so far no longer count. */
    fun reset() {
        count = 0
    }

    companion object {
        const val NEEDED = 5
        /** Whether the five presses work in this build (387: on). */
        const val ENABLED = true

        /** The version as shown: the version alone, or with the build number when it is turned on here. */
        fun shown(versionName: String, versionCode: Int, withBuild: Boolean): String =
            if (withBuild) "$versionName by $versionCode" else versionName
    }
}
