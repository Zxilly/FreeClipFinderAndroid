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
        assertArrayEquals(nonce, packet.copyOfRange(0, 32))
        assertArrayEquals(phone.publicKey, packet.copyOfRange(32, 64))
        assertArrayEquals(plaintext, crypto.eciesDecrypt(server, packet))
        // RFC 7748 Section 6.1 vector: public key is little-endian, libfncrypto shared secret is big-endian.
        val alice = crypto.x25519("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a".fromHex())
        val bobPub = "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f".fromHex()
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", alice.publicKey.toHex())
        val rfc7748Secret = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742".fromHex()
        assertArrayEquals(rfc7748Secret.reversedArray(), alice.agree(bobPub))
    }

    @Test fun rfc5869AndFixedProtocolLabels() {
        val result = crypto.hkdf(ByteArray(22) { 0x0b }, "000102030405060708090a0b0c".fromHex(), "f0f1f2f3f4f5f6f7f8f9".fromHex(), 42)
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", result.toHex())
        val shared = ByteArray(32) { it.toByte() }
        val infos = listOf(
            PairingCrypto.WORK_KEY_1,
            PairingCrypto.WORK_KEY_2,
            "fid" + PairingCrypto.TAG_OWNER_PAIRING_VERIFY_KEY
        )
        // libfncrypto FindNetworkKeyAlgUtils.hkdf(ikm, info, salt=null, 16) uses empty salt and label as info.
        infos.forEach { info ->
            val derived = crypto.hkdf(shared, null, info.encodeToByteArray(), 16)
            assertEquals(16, derived.size)
            assertArrayEquals(derived, crypto.hkdf(shared, ByteArray(0), info.encodeToByteArray(), 16))
        }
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
            assertArrayEquals(crypto.hkdf(z.agree(y.publicKey), null, signed, 16), c2.masterOs)
            val shared = tag.agree(y.publicKey)
            val fid = fids.last()
            assertArrayEquals(crypto.hkdf(shared, null, signed + fid.encodeToByteArray(), 16), crypto.masterTag(c2, fid, 1))
            assertArrayEquals(crypto.hkdf(shared, null, signed, 16), crypto.masterTag(c2, fid, 0))
            val c3y = crypto.c3(y, c2, 0x0102030405060708L, p224)
            assertEquals(524 + (count - 1) * 151, c3y.size)
            assertArrayEquals(y.publicKey, c3y.takeLast(32).toByteArray())
            val wk2 = crypto.hkdf(shared, null, "workkey2".encodeToByteArray(), 16)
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
        val k1 = crypto.hkdf(master, null, PairingSalts.initialLongKey(fid, n, r), 16)
        val k2 = crypto.hkdf(master, null, PairingSalts.nextLongKey(fid, k1, 2), 16)
        val k3 = crypto.hkdf(master, null, PairingSalts.nextLongKey(fid, k2, 3), 16)
        assertArrayEquals(k1, crypto.longKey(master, fid, n, r, 1))
        assertArrayEquals(k2, crypto.longKey(master, fid, n, r, 2))
        assertArrayEquals(k3, crypto.longKey(master, fid, n, r, 3))
        assertEquals(1, PairingCrypto.period(10, 10))
        assertEquals(1, PairingCrypto.period(900_009, 10))
        assertEquals(2, PairingCrypto.period(900_010, 10))
        assertEquals(3, PairingCrypto.period(1_800_010, 10))
    }

    @Test fun upgradeKeyAndShortPeriodRollAlignWithLibFnCrypto() {
        val base = PairingFixture.p224(17)
        val token = ByteArray(32) { (it + 3).toByte() }
        val upgradedPub = crypto.upgradeShareK(token, base.publicKey)
        val upgradedPriv = crypto.upgradeSecretKey(token, base.privateKey)
        val curve = org.bouncycastle.asn1.sec.SECNamedCurves.getByName("secp224r1")
        val expectedPub = curve.g.multiply(java.math.BigInteger(1, upgradedPriv)).getEncoded(false)
        assertArrayEquals(expectedPub, upgradedPub)

        val master = ByteArray(16) { (it + 1).toByte() }
        val n = PairingFixture.nonce
        val r = PairingFixture.r
        val fid = PairingFixture.fids.first()
        val roll1 = crypto.shortPeriodRoll(base.publicKey, master, fid, n, r, 1)
        assertEquals(6, roll1.publicKeyPrefix.size)
        assertArrayEquals(roll1.publicKey.copyOfRange(1, 7), roll1.publicKeyPrefix)
        assertArrayEquals(crypto.longKey(master, fid, n, r, 1), roll1.longKey)
        assertEquals(null, roll1.previous)
        val mac = PairingCrypto.rotatedMac(roll1.publicKeyPrefix)
        assertEquals(17, mac.length)
        assertEquals(0xC0, mac.substring(0, 2).toInt(16) and 0xC0)

        val roll2 = crypto.shortPeriodRoll(base.publicKey, master, fid, n, r, 2)
        assertEquals(32, roll2.previous?.shortToken?.size)
        assertEquals(16, roll2.previous?.longKey?.size)
        assertEquals(0, roll2.previous?.longToken?.size)

        val roll96 = crypto.shortPeriodRoll(base.publicKey, master, fid, n, r, 96)
        assertEquals(32, roll96.previous?.longToken?.size)
    }

    @Test fun c4MapsKeysByFidRegardlessOfOrder() {
        val master = ByteArray(16) { (it + 8).toByte() }
        val nonce = PairingFixture.nonce
        val fids = PairingFixture.fids
        val tagKeys = listOf(PairingFixture.p224(5), PairingFixture.p224(6))
        val reversedPlain = PairingFixture.c4Plain(fids.reversed(), tagKeys.reversed())
        val envelope = PairingFixture.c4c5(crypto, master, fids.first(), nonce, reversedPlain)
        val decoded = crypto.openC4C5(master, fids.first(), fids, envelope, nonce)
        assertArrayEquals(tagKeys[0].publicKey, decoded.keys[0].publicKey)
        assertArrayEquals(tagKeys[1].publicKey, decoded.keys[1].publicKey)
    }

    @Test fun offlineLocationKeyDerivationAndEciesRoundTrip() {
        val base = PairingFixture.p224(17)
        val master = ByteArray(16) { (it + 2).toByte() }
        val fid = PairingFixture.fids.first()
        val pairingTime = 1_700_000_000_000L
        val derived = crypto.deriveOfflineKeys(base.publicKey, base.privateKey, master, fid, PairingFixture.nonce, PairingFixture.r, pairingTime, pairingTime + 60_000L)
        val longKey1 = derived.first { it.keyType == 1 && it.period == 1 }
        val shortKey1 = derived.first { it.keyType == 0 && it.period == 1 }
        assertEquals(64, longKey1.pubKeyHash.length)
        assertEquals(longKey1.pubKeyHash.uppercase(), longKey1.pubKeyHash)
        assertEquals(12, longKey1.firstSixByte.length)
        val curve = org.bouncycastle.asn1.sec.SECNamedCurves.getByName("secp224r1")
        val derivedPub = curve.g.multiply(java.math.BigInteger(1, shortKey1.privateKey)).getEncoded(false)
        assertEquals(PairingCrypto.pubKeyHash(derivedPub), shortKey1.pubKeyHash)

        val payload = """{"latitude":31.2304,"longitude":121.4737,"accuracy":15.5,"status":1}"""
        val (tag, tmpPub, enc) = crypto.encryptOfflineLocation(derivedPub, payload, PairingFixture.p224(99), ByteArray(16) { (it + 7).toByte() })
        val decrypted = crypto.decryptOfflineLocation(shortKey1.privateKey, shortKey1.pubKeyHash, tag, tmpPub, enc)
        assertEquals(payload, decrypted)
    }
}
