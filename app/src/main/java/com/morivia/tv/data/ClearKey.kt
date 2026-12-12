package com.morivia.tv.data

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * What unlocks a ClearKey-protected stream: the keys themselves (key id to key) or the address of a
 * ClearKey license server. Only ClearKey: streams locked with other systems cannot be opened.
 */
data class ClearKey(val keys: Map<String, String> = emptyMap(), val licenseUrl: String? = null) {

    /** The answer a ClearKey license server would give, built from the keys (a JSON Web Key set). */
    fun licenseJson(): ByteArray {
        val list = JSONArray()
        keys.forEach { (kid, key) ->
            list.put(JSONObject().put("kty", "oct").put("kid", base64Url(kid)).put("k", base64Url(key)))
        }
        return JSONObject().put("keys", list).put("type", "temporary").toString().toByteArray()
    }

    companion object {
        private val HEX = Regex("^[0-9a-fA-F]{32}$")

        /** A key or key id as ClearKey wants it: base64url without padding. Hex is converted; base64 is tidied. */
        private fun base64Url(value: String): String {
            val v = value.trim().replace("-", "").takeIf { HEX.matches(it) }
            val bytes = if (v != null) ByteArray(16) { i -> v.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
            else return value.trim().replace('+', '-').replace('/', '_').trimEnd('=')
            return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        }

        /**
         * Reads keys written as text: "kid:key", several joined by commas, a JSON object of kid to key, or
         * a license server address.
         */
        fun parse(text: String?): ClearKey? {
            val t = text?.trim().orEmpty()
            if (t.isEmpty()) return null
            if (t.startsWith("http")) return ClearKey(licenseUrl = t)
            if (t.startsWith("{")) return runCatching { from(JSONObject(t)) }.getOrNull()
            val keys = t.split(',', ';', ' ').mapNotNull { pair ->
                val parts = pair.trim().split(':')
                if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) parts[0].trim() to parts[1].trim() else null
            }.toMap()
            return keys.takeIf { it.isNotEmpty() }?.let { ClearKey(it) }
        }

        /** Reads what an add-on sends: a text form, an object of kid to key, or {keys, licenseUrl}. */
        fun from(value: Any?): ClearKey? = when (value) {
            is String -> parse(value)
            is JSONObject -> {
                val url = value.optString("licenseUrl").ifBlank { value.optString("license_url") }.takeIf { it.startsWith("http") }
                val inner = value.optJSONObject("keys")
                val source = inner ?: value
                val keys = buildMap {
                    source.keys().forEach { k ->
                        val v = source.opt(k)
                        if (v is String && k != "licenseUrl" && k != "license_url" && v.isNotBlank()) put(k, v)
                    }
                }
                if (keys.isEmpty() && url == null) null else ClearKey(keys, url)
            }
            else -> null
        }

        /** The ClearKey part of an add-on stream, wherever the add-on put it. */
        fun ofStream(s: JSONObject): ClearKey? {
            val hints = s.optJSONObject("behaviorHints")
            val drm = s.optJSONObject("drm")
            return listOf(
                s.opt("clearKeys"), hints?.opt("clearKeys"),
                drm?.opt("clearkey"), drm?.opt("clearKey"), drm?.opt("org.w3.clearkey"),
            ).firstNotNullOfOrNull { from(it) }
        }
    }
}
