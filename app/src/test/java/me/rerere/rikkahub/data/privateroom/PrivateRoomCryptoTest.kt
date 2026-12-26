package me.rerere.rikkahub.data.privateroom

import java.util.Base64
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 加密契约单测（纯 JVM，不需要 Android）。 */
class PrivateRoomCryptoTest {
    private val key = ByteArray(32) { (it * 7 + 1).toByte() }
    private val aad = PrivateRoomCrypto.AAD_VAULT.toByteArray(Charsets.UTF_8)

    @Test
    fun seal_open_roundTripsAndUsesFreshNonce() {
        val plain = "私密笔记正文\n第二行".toByteArray(Charsets.UTF_8)
        val first = PrivateRoomCrypto.seal(key, plain, aad)
        val second = PrivateRoomCrypto.seal(key, plain, aad)
        assertEquals(PrivateRoomCrypto.GCM_NONCE_BYTES + plain.size + PrivateRoomCrypto.GCM_TAG_BYTES, first.size)
        assertFalse(first.contentEquals(second))
        assertFalse(first.copyOfRange(PrivateRoomCrypto.GCM_NONCE_BYTES, first.size).contentEquals(plain))
        assertArrayEquals(plain, PrivateRoomCrypto.open(key, first, aad))
        assertArrayEquals(plain, PrivateRoomCrypto.open(key, second, aad))
    }

    @Test
    fun open_rejectsTamperedCiphertextTagNonceAndAad() {
        val plain = "secret".toByteArray(Charsets.UTF_8)
        val sealed = PrivateRoomCrypto.seal(key, plain, aad)
        for (index in sealed.indices) {
            val tampered = sealed.copyOf()
            tampered[index] = (tampered[index].toInt() xor 0x01).toByte()
            try {
                PrivateRoomCrypto.open(key, tampered, aad)
                fail("tampering at byte $index must fail authentication")
            } catch (_: AEADBadTagException) {
                // expected
            }
        }
        try {
            PrivateRoomCrypto.open(key, sealed, PrivateRoomCrypto.AAD_LEGACY_BACKUP.toByteArray(Charsets.UTF_8))
            fail("different AAD must fail authentication")
        } catch (_: AEADBadTagException) {
            // expected
        }
        val wrongKey = key.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
        try {
            PrivateRoomCrypto.open(wrongKey, sealed, aad)
            fail("wrong key must fail authentication")
        } catch (_: AEADBadTagException) {
            // expected
        }
    }

    @Test
    fun vaultBlob_roundTripsAndRejectsBadHeadersAndTruncation() {
        val sealed = PrivateRoomCrypto.seal(key, "abc".toByteArray(), aad)
        val blob = PrivateRoomCrypto.encodeVaultBlob(sealed)
        assertEquals("ELPR", String(blob, 0, 4, Charsets.UTF_8))
        assertEquals(2, blob[7].toInt())
        assertArrayEquals(sealed, PrivateRoomCrypto.decodeVaultBlob(blob))

        val badMagic = blob.copyOf().also { it[0] = 'X'.code.toByte() }
        val badVersion = blob.copyOf().also { it[7] = 3 }
        val badVersion1 = blob.copyOf().also { it[7] = 1 }
        for (bad in listOf(badMagic, badVersion, badVersion1, blob.copyOf(8), blob.copyOf(20), ByteArray(0))) {
            try {
                PrivateRoomCrypto.decodeVaultBlob(bad)
                fail("malformed blob must be rejected")
            } catch (_: PrivateRoomCryptoFormatException) {
                // expected
            }
        }
    }

    @Test
    fun seal_requiresAes256KeyAndLongEnoughBlob() {
        try {
            PrivateRoomCrypto.seal(ByteArray(16), byteArrayOf(1), aad)
            fail("AES-128 key must be rejected by contract")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        try {
            PrivateRoomCrypto.open(key, ByteArray(20), aad)
            fail("too-short sealed blob must be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun legacyDigest_matchesOldSha256JoinDashContract() {
        // 旧版 state.json 明文图案校验：SHA-256("0-1-2-3")。
        assertEquals(
            "224d137833604db324a3fc2845d4054b8fadfc1fb316eaea1c7c66218cdbc502",
            PrivateRoomCrypto.legacyPatternDigest(listOf(0, 1, 2, 3)),
        )
        assertEquals(64, PrivateRoomCrypto.legacyPatternDigest(listOf(0, 1, 2, 3)).length)
    }

    @Test
    fun patternDigestV2_isSaltedDomainSeparatedAndDeterministic() {
        val pattern = listOf(0, 1, 2, 3)
        val saltA = ByteArray(16) { 1 }
        val saltB = ByteArray(16) { 2 }
        val a1 = PrivateRoomCrypto.digestPatternV2(pattern, saltA)
        val a2 = PrivateRoomCrypto.digestPatternV2(pattern, saltA)
        val b = PrivateRoomCrypto.digestPatternV2(pattern, saltB)
        val other = PrivateRoomCrypto.digestPatternV2(listOf(3, 2, 1, 0), saltA)
        assertEquals(a1, a2)
        assertNotEquals(a1, b)
        assertNotEquals(a1, other)
        assertNotEquals(a1, PrivateRoomCrypto.legacyPatternDigest(pattern))
        assertEquals(64, a1.length)
    }

    @Test
    fun isValidPattern_accepts4to9DistinctDigitsOnly() {
        assertTrue(PrivateRoomCrypto.isValidPattern(listOf(0, 1, 2, 3)))
        assertTrue(PrivateRoomCrypto.isValidPattern(listOf(8, 7, 6, 5, 4, 3, 2, 1, 0)))
        assertFalse(PrivateRoomCrypto.isValidPattern(emptyList()))
        assertFalse(PrivateRoomCrypto.isValidPattern(listOf(0, 1, 2)))
        assertFalse(PrivateRoomCrypto.isValidPattern(listOf(0, 1, 1, 2)))
        assertFalse(PrivateRoomCrypto.isValidPattern(listOf(0, 1, 2, 9)))
        assertFalse(PrivateRoomCrypto.isValidPattern(listOf(0, 1, 2, -1)))
    }

    @Test
    fun base64_roundTripsAndRejectsGarbage() {
        val bytes = ByteArray(20) { it.toByte() }
        val encoded = PrivateRoomCrypto.toBase64(bytes)
        assertEquals(encoded, Base64.getEncoder().encodeToString(bytes))
        assertArrayEquals(bytes, PrivateRoomCrypto.fromBase64(encoded))
        assertArrayEquals(bytes, PrivateRoomCrypto.fromB64(encoded))
        assertNull(PrivateRoomCrypto.fromBase64("not base64 !!"))
    }

    @Test
    fun keyring_encodesMagicVersionNonceAndWrappedKey() {
        val nonce = ByteArray(12) { 3 }
        val wrapped = ByteArray(48) { 5 }
        val blob = PrivateRoomFiles.encodeKeyring(nonce, wrapped)
        assertEquals("ELKR", String(blob, 0, 4, Charsets.UTF_8))
        val (n, w) = PrivateRoomFiles.decodeKeyring(blob)
        assertArrayEquals(nonce, n)
        assertArrayEquals(wrapped, w)
        assertEquals(PrivateRoomFiles.KEYRING_FORMAT_VERSION, blob[7].toInt())
    }
}
