package io.github.sim7b.tele.data.remotecontrol

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** A phone paired with this TV: only the hash of its secret is kept, it can be revoked. */
data class PairedPhone(val id: String, val name: String, val tokenHash: String, val pairedAt: Long, val lastSeen: Long) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("hash", tokenHash).put("at", pairedAt).put("seen", lastSeen)

    companion object {
        fun fromJson(json: JSONObject?): PairedPhone? {
            json ?: return null
            val id = json.optString("id").takeIf { it.isNotBlank() } ?: return null
            val hash = json.optString("hash").takeIf { it.length == 64 } ?: return null
            return PairedPhone(id, json.optString("name").take(MAX_NAME), hash, json.optLong("at"), json.optLong("seen"))
        }

        const val MAX_NAME = 60
    }
}

/**
 * Pairing of phones: the TV shows a one-time code (in its QR code) for a few minutes; a phone that opens it gets a
 * long secret of its own, kept in a cookie, and comes back with it until revoked. Codes are refused after a few
 * wrong tries (another device of the network guessing them).
 */
class RemotePairing(
    initial: List<PairedPhone>,
    private val save: (List<PairedPhone>) -> Unit,
    private val random: SecureRandom = SecureRandom()
) {
    @Volatile
    var phones: List<PairedPhone> = initial
        private set

    private var code: String? = null
    private var codeUntil = 0L
    private var wrongTries = 0

    /** A new code, valid [CODE_MS] from [now]: the previous one stops working. */
    @Synchronized
    fun newCode(now: Long = System.currentTimeMillis()): String {
        val value = buildString { repeat(CODE_LENGTH) { append(CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)]) } }
        code = value
        codeUntil = now + CODE_MS
        wrongTries = 0
        return value
    }

    /** The code stops working (the QR code is closed on the TV). */
    @Synchronized
    fun closeCode() {
        code = null
    }

    /** A phone pairs with [typed]: its secret (to keep), null when the code is wrong, expired or refused. */
    @Synchronized
    fun pair(typed: String, name: String, now: Long = System.currentTimeMillis()): String? {
        val current = code ?: return null
        if (now > codeUntil || wrongTries >= MAX_WRONG_TRIES) {
            code = null
            return null
        }
        if (!MessageDigest.isEqual(current.toByteArray(), typed.uppercase().toByteArray())) {
            wrongTries++
            return null
        }
        // One phone per code
        code = null
        val token = ByteArray(TOKEN_BYTES).also { random.nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        val id = ByteArray(ID_BYTES).also { random.nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        val phone = PairedPhone(id, name.take(PairedPhone.MAX_NAME).ifBlank { "Phone" }, hash(token), now, now)
        phones = (phones + phone).takeLast(MAX_PHONES)
        save(phones)
        return token
    }

    /** The phone of [token], null when unknown or revoked. Its last visit is kept at most every [SEEN_EVERY_MS]. */
    @Synchronized
    fun phoneOf(token: String?, now: Long = System.currentTimeMillis()): PairedPhone? {
        if (token.isNullOrEmpty() || token.length > MAX_TOKEN_CHARS) return null
        val hashed = hash(token)
        val phone = phones.firstOrNull { MessageDigest.isEqual(it.tokenHash.toByteArray(), hashed.toByteArray()) } ?: return null
        if (now - phone.lastSeen > SEEN_EVERY_MS) {
            val seen = phone.copy(lastSeen = now)
            phones = phones.map { if (it.id == phone.id) seen else it }
            save(phones)
            return seen
        }
        return phone
    }

    @Synchronized
    fun revoke(id: String) {
        phones = phones.filterNot { it.id == id }
        save(phones)
    }

    companion object {
        const val CODE_LENGTH = 8
        // No 0/O, 1/I: read on a TV screen when typed by hand
        private const val CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        const val CODE_MS = 10 * 60 * 1000L
        const val MAX_WRONG_TRIES = 5
        private const val TOKEN_BYTES = 32
        private const val ID_BYTES = 9
        private const val MAX_TOKEN_CHARS = 128
        const val MAX_PHONES = 10
        private const val SEEN_EVERY_MS = 60 * 60 * 1000L

        fun hash(token: String): String =
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }

        fun toJson(phones: List<PairedPhone>): String = JSONArray().apply { phones.forEach { put(it.toJson()) } }.toString()

        fun fromJson(text: String?): List<PairedPhone> = try {
            val array = JSONArray(text ?: return emptyList())
            (0 until array.length()).mapNotNull { PairedPhone.fromJson(array.optJSONObject(it)) }.take(MAX_PHONES)
        } catch (e: org.json.JSONException) {
            emptyList()
        }
    }
}
