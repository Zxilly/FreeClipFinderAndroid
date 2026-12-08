package com.example.freeclipfinder.protocol

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import org.bouncycastle.asn1.sec.SECNamedCurves
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.HMacDSAKCalculator
import org.bouncycastle.util.BigIntegers
import org.junit.Assert.*
import org.junit.Test

class PairingCryptoTest {
  private val crypto = PairingCrypto(object : SecureRandom() {
    override fun nextBytes(bytes: ByteArray) { bytes.indices.forEach { bytes[it] = (it + 1).toByte() } }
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
    val salts = mapOf(PairingCrypto.WORK_KEY_1 to "93ff3ead736f7377255b441b39d4ce4e",
      PairingCrypto.WORK_KEY_2 to "621c6f5b53426ce91c3db28f539dbb36",
      ("fid" + PairingCrypto.TAG_OWNER_PAIRING_VERIFY_KEY) to "48ec155df7ffe90fa8e5268bdd23fac6")
    salts.forEach { (salt, expected) -> assertEquals(expected, crypto.hkdf(shared, salt.encodeToByteArray(), null, 16).toHex()) }
    val key = crypto.longKey(shared, "fid", byteArrayOf(1, 2), byteArrayOf(3, 4), 513)
    assertEquals("5ea0c3afdcafa6d5764fe2225a536b65", key.toHex())
    assertEquals(1, PairingCrypto.period(900_010, 10))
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

  @Test fun pairingSpecifiedSlicesAndSizes() {
    val c0 = ByteArray(262) { it.toByte() }
    val uid = ByteArray(20) { (it + 10).toByte() }
    assertEquals(PairingCrypto.C0_LEN, c0.size)
    val c1 = crypto.c1(c0, uid)
    assertArrayEquals(c0, c1.copyOfRange(0, 262))
    assertArrayEquals(uid, c1.copyOfRange(262, 282))
    val y = crypto.x25519(ByteArray(32) { (it + 4).toByte() })
    val z = crypto.x25519(ByteArray(32) { (it + 56).toByte() })
    val tag = crypto.x25519(ByteArray(32) { (it + 91).toByte() })
    val random = ByteArray(32) { (it + 11).toByte() }
    val signed = uid + ByteArray(151) + random
    val (signPub, signature) = signature(signed)
    val wk1 = crypto.hkdf(z.agree(y.publicKey), "workkey1".encodeToByteArray(), null, 16)
    val packet = z.publicKey + crypto.gcm(wk1, signed + signature, z.publicKey)
    val c2 = crypto.openC2(y, packet, signPub)
    assertArrayEquals(uid, c2.uid)
    assertArrayEquals(random, c2.random)
    assertArrayEquals(signature, c2.signature)
    assertArrayEquals(crypto.hkdf(z.agree(y.publicKey), signed, null, 16), c2.masterOs)
    val p224 = crypto.p224()
    assertEquals(28, p224.privateKey.size)
    assertEquals(57, p224.publicKey.size)
    val c3 = crypto.c3(y, tag.publicKey, 0x0102030405060708L, c2.uid, c2.signature, p224)
    assertEquals(181, c3.size)
    assertEquals(524, PairingCrypto.C3_Y_LEN)
    val wk2 = crypto.hkdf(tag.agree(y.publicKey), "workkey2".encodeToByteArray(), null, 16)
    val origin = crypto.openGcm(wk2, c3, y.publicKey)
    assertEquals("0807060504030201", origin.copyOfRange(0, 8).toHex())
    assertArrayEquals(uid, origin.copyOfRange(8, 28))
    assertArrayEquals(signature, origin.copyOfRange(28, 92))
    assertArrayEquals(p224.publicKey, origin.copyOfRange(92, 149))
    val master = ByteArray(16) { (it + 8).toByte() }
    val nonce = ByteArray(32) { (it + 13).toByte() }
    val vk = crypto.hkdf(master, "fidTagOwnerPairingVerifyKey".encodeToByteArray(), null, 16)
    for (c4size in listOf(107, 110)) {
      val clear = ByteArray(c4size - 34) + "00".encodeToByteArray()
      val c4 = crypto.gcm(vk, clear, nonce)
      assertEquals(c4size, c4.size)
      assertArrayEquals(clear, crypto.openC4(master, "fid", c4, nonce))
    }
    assertEquals(142, PairingCrypto.c4c5Length(1))
    assertEquals(271, PairingCrypto.c4c5Length(2))
    val declaredEnvelope = ByteArray(271) { it.toByte() }
    assertArrayEquals(declaredEnvelope.copyOfRange(191, 271), crypto.c5(declaredEnvelope, 2))
  }

  private fun signature(message: ByteArray): Pair<ByteArray, ByteArray> {
    val curve = SECNamedCurves.getByName("secp256r1")
    val domain = ECDomainParameters(curve.curve, curve.g, curve.n, curve.h)
    val private = BigInteger.valueOf(41)
    val signer = ECDSASigner(HMacDSAKCalculator(SHA256Digest()))
    signer.init(true, ECPrivateKeyParameters(private, domain))
    val result = signer.generateSignature(MessageDigest.getInstance("SHA-256").digest(message))
    return curve.g.multiply(private).getEncoded(false) to
      (BigIntegers.asUnsignedByteArray(32, result[0]) + BigIntegers.asUnsignedByteArray(32, result[1]))
  }
}
