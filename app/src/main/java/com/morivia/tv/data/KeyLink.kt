package com.morivia.tv.data

import android.util.Base64
import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * An API key typed on morivia.app instead of with the remote. The TV makes a code, a secret and a key pair;
 * the page locks the API key with the TV's public key (ECDH P-256, then AES-GCM), so Morivia's server only
 * passes on a sealed copy that this TV alone can open. No sign-in is needed: the code is enough.
 */
class KeyLink private constructor(
    private val account: AccountStore,
    val code: String,
    private val secret: String,
    private val pair: KeyPair,
) {
    /** The page the QR code opens, with the code already filled in. */
    val webUrl: String get() = "$PAGE?k=$code"

    /** The key the page sent, or null while nothing has come. */
    suspend fun take(): String? {
        val text = account.publicRpc("key_take", JSONObject().put("p_code", code).put("p_secret", secret)).trim()
        val sealed = when {
            text.isEmpty() || text == "null" -> return null
            text.startsWith("\"") -> runCatching { JSONObject("{\"v\":$text}").optString("v") }.getOrNull()
            else -> text
        } ?: return null
        return runCatching { open(JSONObject(sealed)) }.getOrNull()
    }

    /** Tells the page how it went: "ok", or what went wrong, which the page shows. */
    suspend fun answer(text: String) {
        runCatching { account.publicRpc("key_answer", JSONObject().put("p_code", code).put("p_secret", secret).put("p_answer", text)) }
    }

    /** Takes the code away on the server; it would run out by itself within minutes anyway. */
    suspend fun drop() {
        runCatching { account.publicRpc("key_answer", JSONObject().put("p_code", code).put("p_secret", secret).put("p_answer", "").put("p_drop", true)) }
    }

    private fun open(sealed: JSONObject): String? {
        if (sealed.optInt("v") != 1) return null
        val theirs = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decode(sealed.getString("epk"))))
        val agreement = KeyAgreement.getInstance("ECDH").apply {
            init(pair.private)
            doPhase(theirs, true)
        }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(agreement.generateSecret())
        digest.update(LABEL.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(digest.digest(), "AES"), GCMParameterSpec(128, decode(sealed.getString("iv"))))
        return String(cipher.doFinal(decode(sealed.getString("ct"))), Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
    }

    companion object {
        const val PAGE = "https://morivia.app/"

        /** Where the code is typed by hand. */
        const val TYPE_PAGE = "https://morivia.app/key"
        private const val LABEL = "morivia-key-v1"

        /** Makes a code for [service] and registers it; [keyPage] is where the viewer finds the key. */
        suspend fun start(account: AccountStore, service: String, keyPage: String): KeyLink {
            val random = SecureRandom()
            val code = String(CharArray(AccountStore.CODE_LENGTH) { AccountStore.CODE_LETTERS[random.nextInt(AccountStore.CODE_LETTERS.length)] })
            val secret = ByteArray(24).also { random.nextBytes(it) }
                .let { Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP) }
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()
            val publicKey = Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP)
            account.publicRpc(
                "key_create",
                JSONObject().put("p_code", code).put("p_secret", secret).put("p_service", service)
                    .put("p_key_page", keyPage).put("p_public_key", publicKey),
            )
            return KeyLink(account, code, secret, pair)
        }

        private fun decode(text: String): ByteArray = Base64.decode(text, Base64.DEFAULT)
    }
}
