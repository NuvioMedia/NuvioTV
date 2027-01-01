package com.nuvio.tv.core.usenet

import java.nio.CharBuffer
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * v1 = Base64(salt[16] || nonce[12] || AES-256-GCM ciphertext and 128-bit tag).
 * PBKDF2-HMAC-SHA256 derives the key from the exact UTF-8 bytes of the passphrase.
 * Call on a worker thread; both encryption and decryption deliberately cost CPU time.
 */
@OptIn(ExperimentalEncodingApi::class)
internal object UsenetBackupCipher {
    const val MIN_PASSPHRASE_LENGTH = 12
    const val MAX_PASSPHRASE_LENGTH = 256
    const val MAX_PLAINTEXT_BYTES = 512 * 1024
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    private const val HEADER_BYTES = SALT_BYTES + NONCE_BYTES
    private const val ITERATIONS = 600_000
    private const val MAX_ENCODED_CHARS = 4 * ((MAX_PLAINTEXT_BYTES + HEADER_BYTES + TAG_BYTES + 2) / 3)
    private val aad = "NuvioTV:Usenet:credentials:v1".toByteArray(Charsets.UTF_8)
    private val random = SecureRandom()

    fun encrypt(plaintext: ByteArray, passphrase: CharArray): String {
        require(plaintext.size in 1..MAX_PLAINTEXT_BYTES)
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher = cipher(Cipher.ENCRYPT_MODE, passphrase, salt, nonce)
        return Base64.encode(salt + nonce + cipher.doFinal(plaintext))
    }

    fun decrypt(encoded: String, passphrase: CharArray): ByteArray {
        require(encoded.length in 1..MAX_ENCODED_CHARS)
        val bytes = Base64.decode(encoded)
        require(bytes.size in (HEADER_BYTES + TAG_BYTES + 1)..(HEADER_BYTES + TAG_BYTES + MAX_PLAINTEXT_BYTES))
        val salt = bytes.copyOfRange(0, SALT_BYTES)
        val nonce = bytes.copyOfRange(SALT_BYTES, HEADER_BYTES)
        val cipher = cipher(Cipher.DECRYPT_MODE, passphrase, salt, nonce)
        return cipher.doFinal(bytes, HEADER_BYTES, bytes.size - HEADER_BYTES)
    }

    private fun cipher(mode: Int, passphrase: CharArray, salt: ByteArray, nonce: ByteArray): Cipher {
        val key = deriveKey(passphrase, salt)
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
                updateAAD(aad)
            }
        } finally {
            key.fill(0)
        }
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray): ByteArray {
        require(passphrase.size in MIN_PASSPHRASE_LENGTH..MAX_PASSPHRASE_LENGTH)
        require(Charsets.UTF_8.newEncoder().canEncode(CharBuffer.wrap(passphrase)))
        val factory = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        } catch (_: NoSuchAlgorithmException) {
            return deriveLegacyKey(passphrase, salt)
        }
        val spec = PBEKeySpec(passphrase, salt, ITERATIONS, 256)
        return try {
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** Compatibility path for devices without the JCA PBKDF2-HMAC-SHA256 factory (notably API 24/25). */
    internal fun deriveLegacyKey(passphrase: CharArray, salt: ByteArray): ByteArray {
        val encoded = Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(passphrase))
        val password = ByteArray(encoded.remaining())
        try {
            encoded.get(password)
            // PBKDF2's single block is enough for a 256-bit key. HmacSHA256 is available on API 24,
            // where the PBKDF2WithHmacSHA256 SecretKeyFactory is not guaranteed to be present.
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(password, "HmacSHA256")) }
            val u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
            try {
                val key = u.copyOf()
                repeat(ITERATIONS - 1) {
                    mac.update(u)
                    mac.doFinal(u, 0)
                    for (i in key.indices) key[i] = (key[i].toInt() xor u[i].toInt()).toByte()
                }
                return key
            } finally {
                u.fill(0)
            }
        } finally {
            password.fill(0)
            encoded.clear()
            while (encoded.hasRemaining()) encoded.put(0)
        }
    }
}
