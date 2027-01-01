package com.nuvio.tv.core.usenet

import javax.crypto.AEADBadTagException
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

@OptIn(ExperimentalEncodingApi::class)
class UsenetBackupCipherTest {
    private val passphrase = "synthetic-päss-🔑".toCharArray()
    private val payload = "synthetic-üser".toByteArray(Charsets.UTF_8)

    @Test
    fun decryptsIndependentVersionOneFixture() {
        // Python hashlib.pbkdf2_hmac and cryptography.AESGCM, with ascending salt/nonce bytes.
        val fixture = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaG3np6GZRoCi/3FSBdsT0rEwPC+qK5VeDn6wPyt4prEs="
        assertArrayEquals(payload, UsenetBackupCipher.decrypt(fixture, passphrase))
    }

    @Test
    fun legacyKdfMatchesIndependentUnicodeVector() {
        val expected = "3c9f800476d673ac6703ba30a41fce303705244b1ad3c879fd287bcb1f19ba31"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertArrayEquals(expected, UsenetBackupCipher.deriveLegacyKey(passphrase, ByteArray(16) { it.toByte() }))
    }

    @Test
    fun roundTripsUnicodeAndRandomizesEachExport() {
        val first = UsenetBackupCipher.encrypt(payload, passphrase)
        val second = UsenetBackupCipher.encrypt(payload, passphrase)
        assertNotEquals(first, second)
        assertArrayEquals(payload, UsenetBackupCipher.decrypt(first, passphrase))
        assertArrayEquals(payload, UsenetBackupCipher.decrypt(second, passphrase))
    }

    @Test
    fun rejectsWrongPassphraseAndTampering() {
        val encoded = UsenetBackupCipher.encrypt(payload, passphrase)
        assertThrows(AEADBadTagException::class.java) {
            UsenetBackupCipher.decrypt(encoded, "incorrect-passphrase".toCharArray())
        }
        val tampered = Base64.decode(encoded).also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertThrows(AEADBadTagException::class.java) {
            UsenetBackupCipher.decrypt(Base64.encode(tampered), passphrase)
        }
    }

    @Test
    fun rejectsInvalidLengthsAndMalformedEncoding() {
        assertThrows(IllegalArgumentException::class.java) { UsenetBackupCipher.decrypt("!", passphrase) }
        assertThrows(IllegalArgumentException::class.java) { UsenetBackupCipher.decrypt("AAAA", passphrase) }
        assertThrows(IllegalArgumentException::class.java) {
            UsenetBackupCipher.decrypt("A".repeat(1024 * 1024), passphrase)
        }
        assertThrows(IllegalArgumentException::class.java) {
            UsenetBackupCipher.encrypt(ByteArray(UsenetBackupCipher.MAX_PLAINTEXT_BYTES + 1), passphrase)
        }
        assertThrows(IllegalArgumentException::class.java) {
            UsenetBackupCipher.encrypt(payload, CharArray(UsenetBackupCipher.MIN_PASSPHRASE_LENGTH - 1) { 'x' })
        }
        assertThrows(IllegalArgumentException::class.java) {
            UsenetBackupCipher.encrypt(payload, CharArray(UsenetBackupCipher.MAX_PASSPHRASE_LENGTH + 1) { 'x' })
        }
    }
}
