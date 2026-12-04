package com.oscartv

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/**
 * Request signer for the Oscar TV backend.
 *
 * Every `/api/` call must carry `X-Iron-Sig`, `X-Iron-Ts` and `X-Iron-Nonce`.
 * The app computes the key from `SHA256(signing-cert DER)` and the package name
 * inside a native library; both are public constants, so the key is fully
 * reproducible offline and no attestation or external service is needed.
 *
 *   seed = "<cert_sha256>|com.drama.mp4"
 *   t    = seed XOR "OscarTV" -> reverse -> XOR "IronGuard"
 *   K    = SHA256(SHA256(SHA256(t)))
 *   sig  = HMAC_SHA256(K, "<path>|<ts>|<nonce>")
 *
 * `path` is the URL path only: the query string is NOT part of the signature.
 */
object OscarSign {

    private const val PACKAGE_NAME = "com.drama.mp4"

    /** SHA-256 of the DER signing certificate (APK Signature Scheme v2). */
    private const val CERT_SHA256 =
        "6e2fcda8631eb49ebcba4ca8ef4c597abe84654c7d3e8096db32bdd21ecf763f"

    /** Constant version of the derived key, kept for documentation. */
    const val KEY_HEX = "9ef3a33307a80297903ef62dfd7b840e8a558405a1acc875c5a24ac664781ae3"

    private const val XOR_A = "OscarTV"
    private const val XOR_B = "IronGuard"

    private val KEY: ByteArray by lazy {
        var bytes = ("$CERT_SHA256|$PACKAGE_NAME").toByteArray(Charsets.UTF_8)

        bytes = ByteArray(bytes.size) { i ->
            (bytes[i].toInt() xor XOR_A[i % XOR_A.length].code).toByte()
        }
        bytes = bytes.reversedArray()
        bytes = ByteArray(bytes.size) { i ->
            (bytes[i].toInt() xor XOR_B[i % XOR_B.length].code).toByte()
        }

        val digest = MessageDigest.getInstance("SHA-256")
        repeat(3) { bytes = digest.digest(bytes) }
        bytes
    }

    /**
     * @param path URL path only, e.g. `/api/movies/show.php`. A leading slash is
     *   added when missing; the query string must never be included.
     * @param timestamp Unix seconds, already corrected for server clock skew
     */
    fun headers(path: String, timestamp: Long = System.currentTimeMillis() / 1000): Map<String, String> {
        val signedPath = if (path.startsWith("/")) path else "/$path"
        val ts = timestamp.toString()
        val nonce = ByteArray(4).also { Random.nextBytes(it) }.toHex()
        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(KEY, "HmacSHA256"))
        }
        val signature = mac.doFinal("$signedPath|$ts|$nonce".toByteArray(Charsets.UTF_8)).toHex()
        return mapOf(
            "X-Iron-Sig" to signature,
            "X-Iron-Ts" to ts,
            "X-Iron-Nonce" to nonce,
            "User-Agent" to "okhttp/4.12.0",
        )
    }

    private fun ByteArray.toHex(): String = buildString(size * 2) {
        for (byte in this@toHex) {
            val value = byte.toInt() and 0xFF
            append(HEX[value ushr 4])
            append(HEX[value and 0x0F])
        }
    }

    private val HEX = "0123456789abcdef".toCharArray()
}
