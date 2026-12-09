package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.PairingKey
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PairingKeyTransferTest {
    @Test
    fun base45MatchesRfc9285Vectors() {
        assertEquals("BB8", PairingKeyTransfer.Base45.encode("AB".encodeToByteArray()))
        assertEquals("%69 VD92EX0", PairingKeyTransfer.Base45.encode("Hello!!".encodeToByteArray()))
        assertEquals("UJCLQE7W581", PairingKeyTransfer.Base45.encode("base-45".encodeToByteArray()))
        assertEquals("ietf!", PairingKeyTransfer.Base45.decode("QED8WEX0").decodeToString())
        // Single byte 36 -> ' ' (index 36) + '0' (index 0); leading/trailing spaces are valid Base45 chars
        val spaceEncoded = PairingKeyTransfer.Base45.encode(byteArrayOf(36))
        assertEquals(" 0", spaceEncoded)
        assertArrayEquals(byteArrayOf(36), PairingKeyTransfer.Base45.decode(spaceEncoded))
    }

    @Test
    fun roundTripsThreeFidFreeClipCompositeCompactly() {
        val crypto = PairingCrypto()
        val n = ByteArray(32) { (it + 1).toByte() }
        val r = ByteArray(32) { (it + 41).toByte() }
        val uid = ByteArray(20) { (it + 81).toByte() }
        val mkOs = ByteArray(16) { (it + 101).toByte() }
        val keys = listOf(
            sampleKey(crypto, "0123456789ABCDEF012345", "0123456789ABCDEF012345", 1, n, r, uid, mkOs),
            sampleKey(crypto, "0123456789ABCDEF012346", "0123456789ABCDEF012345", 2, n, r, uid, mkOs),
            sampleKey(crypto, "0123456789ABCDEF012347", "0123456789ABCDEF012345", 3, n, r, uid, mkOs)
        )

        val encoded = PairingKeyTransfer.encode(keys)
        assertTrue(encoded.startsWith(PairingKeyTransfer.PREFIX))
        assertTrue(encoded.all { it in PairingKeyTransfer.Base45.ALPHABET })
        // Compact enough for QR Version 13 Alphanumeric (<= 560 chars)
        assertTrue("Expected <= 560 chars, got ${encoded.length}", encoded.length <= 560)

        val decoded = PairingKeyTransfer.decode(encoded, ownerId = "new-owner")
        assertEquals(3, decoded.size)
        for (i in keys.indices) {
            val expected = keys[i]
            val actual = decoded[i]
            assertEquals(expected.fid, actual.fid)
            assertEquals(expected.sn, actual.sn)
            assertEquals(expected.mac, actual.mac)
            assertArrayEquals(expected.mkTO, actual.mkTO)
            assertArrayEquals(expected.n, actual.n)
            assertArrayEquals(expected.r, actual.r)
            assertEquals(expected.bindTime, actual.bindTime)
            assertEquals(expected.pairingTime, actual.pairingTime)
            assertEquals(expected.productId, actual.productId)
            assertEquals(expected.displayName, actual.displayName)
            assertArrayEquals(expected.uid, actual.uid)
            assertArrayEquals(expected.keyP, actual.keyP)
            assertArrayEquals(expected.skc, actual.skc)
            assertArrayEquals(expected.mkOs, actual.mkOs)
            assertEquals("new-owner", actual.ownerId)
        }
    }

    @Test
    fun roundTripsNullableFieldsRawKeyPAndDistinctGroupsLosslessly() {
        val k1 = PairingKey(
            fid = "FID-A",
            sn = "SN-DIFFERENT",
            mac = "aa:bb:cc:dd:ee:01",
            mkTO = byteArrayOf(1, 2, 3, 4),
            n = byteArrayOf(5, 6),
            r = byteArrayOf(7, 8),
            bindTime = 1000L,
            pairingTime = 2000L,
            productId = "ZAAS",
            displayName = "Earbud A",
            uid = null,
            keyP = null,
            skc = null,
            mkOs = null,
            ownerId = "owner-1"
        )
        val k2 = PairingKey(
            fid = "FID-B",
            sn = "FID-B",
            mac = "AA:BB:CC:DD:EE:02",
            mkTO = byteArrayOf(9, 10, 11, 12),
            n = byteArrayOf(13, 14),
            r = byteArrayOf(15, 16),
            bindTime = 4000500L,
            pairingTime = 4000L,
            productId = "OTHER",
            displayName = "Tag B",
            uid = byteArrayOf(21, 22),
            keyP = byteArrayOf(23, 24),
            skc = byteArrayOf(25, 26),
            mkOs = byteArrayOf(27, 28),
            ownerId = "owner-1"
        )

        val decoded = PairingKeyTransfer.decode(PairingKeyTransfer.encode(listOf(k1, k2)), ownerId = "owner-2")
        assertEquals(2, decoded.size)
        assertEquals("FID-A", decoded[0].fid)
        assertEquals("SN-DIFFERENT", decoded[0].sn)
        assertEquals("aa:bb:cc:dd:ee:01", decoded[0].mac)
        assertEquals(1000L, decoded[0].bindTime)
        assertEquals(2000L, decoded[0].pairingTime)
        assertEquals(null, decoded[0].uid)
        assertEquals(null, decoded[0].keyP)
        assertEquals(null, decoded[0].skc)
        assertEquals(null, decoded[0].mkOs)
        assertEquals("FID-B", decoded[1].fid)
        assertEquals("FID-B", decoded[1].sn)
        assertEquals("AA:BB:CC:DD:EE:02", decoded[1].mac)
        assertEquals(4000500L, decoded[1].bindTime)
        assertArrayEquals(k2.uid, decoded[1].uid)
        assertArrayEquals(k2.keyP, decoded[1].keyP)
        assertArrayEquals(k2.skc, decoded[1].skc)
        assertArrayEquals(k2.mkOs, decoded[1].mkOs)
    }

    @Test
    fun rejectsEmptyCorruptedAndInvalidPayloads() {
        val crypto = PairingCrypto()
        assertFailsWith(Problem.MISSING) { PairingKeyTransfer.encode(emptyList()) }
        assertFailsWith(Problem.FORMAT) { PairingKeyTransfer.decode("not-a-key", "owner") }
        assertFailsWith(Problem.FORMAT) { PairingKeyTransfer.decode("FCK1:AAAA", "owner") }
        assertFailsWith(Problem.FORMAT) { PairingKeyTransfer.decode("FCK2:", "owner") }
        assertFailsWith(Problem.FORMAT) { PairingKeyTransfer.decode("FCK2:lowercase", "owner") }
        assertFailsWith(Problem.FORMAT) { PairingKeyTransfer.decode("FCK2:ZZZ", "owner") }

        val valid = PairingKeyTransfer.encode(
            listOf(
                sampleKey(
                    crypto,
                    "FID1",
                    "FID1",
                    1,
                    ByteArray(32),
                    ByteArray(32),
                    ByteArray(20),
                    ByteArray(16)
                )
            )
        )
        val flipped = valid.dropLast(1) + if (valid.last() == '0') '1' else '0'
        assertFailsWith(Problem.FORMAT) { PairingKeyTransfer.decode(flipped, "owner") }
        assertFailsWith(Problem.FORMAT) { PairingKeyTransfer.decode(valid.dropLast(9), "owner") }
    }

    private fun sampleKey(
        crypto: PairingCrypto,
        fid: String,
        sn: String,
        seed: Int,
        n: ByteArray,
        r: ByteArray,
        uid: ByteArray,
        mkOs: ByteArray
    ): PairingKey {
        val pair = crypto.p224()
        return PairingKey(
            fid = fid,
            sn = sn,
            mac = "AA:BB:CC:DD:EE:FF",
            mkTO = ByteArray(16) { (it + seed * 11).toByte() },
            n = n,
            r = r,
            bindTime = 1796828783456L,
            pairingTime = 1796828780L,
            productId = "ZAAS",
            displayName = "HUAWEI FreeClip 2",
            uid = uid,
            keyP = pair.publicKey,
            skc = pair.privateKey,
            mkOs = mkOs,
            ownerId = "owner-original"
        )
    }

    private fun assertFailsWith(expected: Problem, block: () -> Unit) {
        try {
            block()
            fail("Expected ProtocolException($expected)")
        } catch (error: ProtocolException) {
            assertEquals(expected, error.problem)
        }
    }
}
