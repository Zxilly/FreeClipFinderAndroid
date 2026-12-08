package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.ProtocolException
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PairingCryptoTest {
    private val crypto = PairingCrypto(object : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) {
            bytes.indices.forEach { bytes[it] = (it + 1).toByte() }
        }
    })

    @Test fun eciesFixedVector() {
        val phone = crypto.x25519(ByteArray(32) { (it + 1).toByte() })
        val server = crypto.x25519(ByteArray(32) { (it + 33).toByte() })
        val nonce = ByteArray(32) { (it + 65).toByte() }
        val plaintext = "FreeClip".encodeToByteArray()
        val packet = crypto.eciesEncrypt(server.publicKey, plaintext, phone, nonce)
        assertEquals("4142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f6007a37cbc142093c8b755dc1b10e86cb426374ad16aa853ed0bdfc0b2b86d1c7cbf88970afef3d39d8c0feaee4090d92a03fd7810f412fb24", packet.toHex())
        assertArrayEquals(nonce, packet.copyOfRange(0, 32))
        assertArrayEquals(phone.publicKey, packet.copyOfRange(32, 64))
        assertArrayEquals(plaintext, crypto.eciesDecrypt(server, packet))
    }

    @Test fun rfc5869AndFixedProtocolLabels() {
        val result = crypto.hkdf(ByteArray(22) { 0x0b }, "000102030405060708090a0b0c".fromHex(), "f0f1f2f3f4f5f6f7f8f9".fromHex(), 42)
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", result.toHex())
        val shared = ByteArray(32) { it.toByte() }
        val salts = mapOf(
            PairingCrypto.WORK_KEY_1 to "93ff3ead736f7377255b441b39d4ce4e",
            PairingCrypto.WORK_KEY_2 to "621c6f5b53426ce91c3db28f539dbb36",
            ("fid" + PairingCrypto.TAG_OWNER_PAIRING_VERIFY_KEY) to "48ec155df7ffe90fa8e5268bdd23fac6"
        )
        salts.forEach { (salt, expected) -> assertEquals(expected, crypto.hkdf(shared, salt.encodeToByteArray(), null, 16).toHex()) }
        assertEquals(900_010, PairingCrypto.bindBaseTime(999_999, 10))
    }

    @Test fun gcmIvShapeAndAuthentication() {
        val key = ByteArray(16) { it.toByte() }
        val data = "find network".encodeToByteArray()
        val iv = ByteArray(16) { (it + 1).toByte() }
        val aad = byteArrayOf(2, 7)
        val explicit = crypto.gcm(key, data, aad, iv)
        val envelope = crypto.gcm(key, data, aad)
        assertEquals(data.size + 16, explicit.size)
        assertEquals(data.size + 32, envelope.size)
        assertArrayEquals(iv, envelope.copyOfRange(0, 16))
        assertArrayEquals(explicit, envelope.copyOfRange(16, envelope.size))
        assertArrayEquals(data, crypto.openGcm(key, explicit, aad, iv))
        assertArrayEquals(data, crypto.openGcm(key, envelope, aad))
        envelope[envelope.lastIndex] = 0
        assertThrows(ProtocolException::class.java) { crypto.openGcm(key, envelope, aad) }
    }

    @Test fun c1C2AndC3UseTheSignedValueAndExactOffsets() {
        val c0 = ByteArray(263) { it.toByte() }
        val nonce = PairingFixture.nonce
        val y = crypto.x25519(ByteArray(32) { (it + 4).toByte() })
        val z = crypto.x25519(ByteArray(32) { (it + 56).toByte() })
        val tag = crypto.x25519(ByteArray(32) { (it + 91).toByte() })
        val c1 = crypto.c1(nonce, y.publicKey, c0)
        assertArrayEquals(nonce, c1.copyOfRange(0, 32))
        assertArrayEquals(y.publicKey, c1.copyOfRange(32, 64))
        assertArrayEquals(c0, c1.copyOfRange(64, 327))
        assertThrows(IllegalArgumentException::class.java) { crypto.c1(nonce, y.publicKey, ByteArray(261)) }

        val p224 = crypto.p224()
        assertEquals(28, p224.privateKey.size)
        assertEquals(57, p224.publicKey.size)
        for (count in 1..2) {
            val fids = PairingFixture.fids.take(count)
            val signed = PairingFixture.signedC2(tag.publicKey, fids)
            val signature = PairingFixture.sign(signed)
            val packet = PairingFixture.c2(crypto, z, y.publicKey, signed, signature)
            val c2 = crypto.openC2(y, packet, PairingFixture.signPublic)
            assertEquals(244 + 151 * count, c2.signed.size + c2.signature.size)
            assertArrayEquals(signed, c2.signed)
            assertArrayEquals(PairingFixture.uid, c2.uid)
            assertArrayEquals(signature, c2.signature)
            assertEquals(fids, c2.fids)
            assertArrayEquals(tag.publicKey, c2.tagPublic)
            assertArrayEquals(PairingFixture.r, c2.random)
            assertArrayEquals(crypto.hkdf(z.agree(y.publicKey), signed, null, 16), c2.masterOs)
            val shared = tag.agree(y.publicKey)
            val fid = fids.last()
            assertArrayEquals(crypto.hkdf(shared, signed + fid.encodeToByteArray(), null, 16), crypto.masterTag(c2, fid, 1))
            assertArrayEquals(crypto.hkdf(shared, signed, null, 16), crypto.masterTag(c2, fid, 0))
            val c3y = crypto.c3(y, c2, 0x0102030405060708L, p224)
            assertEquals(524 + (count - 1) * 151, c3y.size)
            assertArrayEquals(y.publicKey, c3y.takeLast(32).toByteArray())
            val wk2 = crypto.hkdf(shared, "workkey2".encodeToByteArray(), null, 16)
            val origin = crypto.openGcm(wk2, c3y.copyOf(c3y.size - 32), y.publicKey)
            assertEquals(8 + signed.size + 64 + 57, origin.size)
            assertEquals("0807060504030201", origin.copyOfRange(0, 8).toHex())
            assertArrayEquals(signed, origin.copyOfRange(8, 8 + signed.size))
            assertArrayEquals(signature, origin.copyOfRange(8 + signed.size, origin.size - 57))
            assertArrayEquals(p224.publicKey, origin.copyOfRange(origin.size - 57, origin.size))
            val invalid = PairingFixture.c2(crypto, z, y.publicKey, signed, ByteArray(64))
            assertEquals(
                "C2_SIGNATURE",
                assertThrows(ProtocolException::class.java) { crypto.openC2(y, invalid, PairingFixture.signPublic) }.code
            )
        }
    }

    @Test fun c4c5SingleAndMultiFidSplitAndValidate() {
        val master = ByteArray(16) { (it + 8).toByte() }
        val nonce = PairingFixture.nonce
        val phone = PairingFixture.p224(12)
        for (count in 1..2) {
            val fids = PairingFixture.fids.take(count)
            val fid = fids.first()
            val tag = List(count) { PairingFixture.p224(5 + it) }
            val clear = PairingFixture.c4Plain(fids, tag)
            assertEquals(if (count == 1) 110 else 239, clear.size)
            val envelope = PairingFixture.c4c5(crypto, master, fid, nonce, clear)
            assertEquals(if (count == 1) 222 else 351, envelope.size)
            assertEquals(if (count == 1) 142 else 271, envelope.size - PairingCrypto.C5_LEN)
            val decoded = crypto.openC4C5(master, fid, fids, envelope, nonce)
            for ((index, share) in decoded.keys.withIndex()) {
                assertArrayEquals(tag[index].privateKey, share.privateKey)
                assertArrayEquals(tag[index].publicKey, share.publicKey)
                val combined = crypto.combine224(phone, share)
                assertArrayEquals(PairingFixture.p224(17 + index).privateKey, combined.privateKey)
                assertArrayEquals(PairingFixture.p224(17 + index).publicKey, combined.publicKey)
            }
            assertArrayEquals(PairingFixture.c5, decoded.c5)
            val badStatus = PairingFixture.c4c5(crypto, master, fid, nonce, PairingFixture.c4Plain(fids, tag, "01"))
            assertEquals(
                "C4_STATUS",
                assertThrows(ProtocolException::class.java) { crypto.openC4C5(master, fid, fids, badStatus, nonce) }.code
            )
            assertThrows(ProtocolException::class.java) { crypto.openC4C5(master, fid, fids, envelope.copyOf(envelope.size - 1), nonce) }
        }
    }

    @Test fun ltkChainUsesPairingTimeAndPreviousKey() {
        val master = ByteArray(16) { it.toByte() }
        val n = ByteArray(32) { it.toByte() }
        val r = ByteArray(32) { (it + 32).toByte() }
        val fid = PairingFixture.fids.first()
        val vectors = listOf("72f4ebb765b67a33a8dfe39ab8d97a43", "3d20890c3a4bc99a670bede37ba0d0a5", "8722c2e899a7536dbe60c4c22dd973a5")
        for ((index, vector) in vectors.withIndex()) assertEquals(vector, crypto.longKey(master, fid, n, r, index + 1).toHex())
        assertEquals(1, PairingCrypto.period(10, 10))
        assertEquals(1, PairingCrypto.period(900_009, 10))
        assertEquals(2, PairingCrypto.period(900_010, 10))
        assertEquals(3, PairingCrypto.period(1_800_010, 10))
    }
}
