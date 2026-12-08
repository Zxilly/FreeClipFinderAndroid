package com.example.freeclipfinder.protocol

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import org.bouncycastle.asn1.sec.SECNamedCurves
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.generators.ECKeyPairGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.*
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.util.BigIntegers

class X25519KeyPair(private val key: X25519PrivateKeyParameters) {
  val publicKey: ByteArray get() = key.generatePublicKey().encoded
  fun agree(publicKey: ByteArray): ByteArray {
    require(publicKey.size == 32)
    return ByteArray(32).also { key.generateSecret(X25519PublicKeyParameters(publicKey), it, 0) }
  }
}

class P224KeyPair(val privateKey: ByteArray, val publicKey: ByteArray)

class PairingCrypto(private val randomness: SecureRandom = SecureRandom()) {
  fun x25519(privateKey: ByteArray? = null) =
    X25519KeyPair(privateKey?.let { require(it.size == 32); X25519PrivateKeyParameters(it) }
      ?: X25519PrivateKeyParameters(randomness))

  fun p224(): P224KeyPair {
    val domain = domain("secp224r1")
    val generator = ECKeyPairGenerator().apply { init(ECKeyGenerationParameters(domain, randomness)) }
    val pair = generator.generateKeyPair()
    return P224KeyPair(
      BigIntegers.asUnsignedByteArray(PRIVATE_KEY_224, (pair.private as ECPrivateKeyParameters).d),
      (pair.public as ECPublicKeyParameters).q.getEncoded(false),
    )
  }

  fun hkdf(ikm: ByteArray, salt: ByteArray?, info: ByteArray?, size: Int): ByteArray {
    val generator = HKDFBytesGenerator(SHA256Digest()).apply { init(HKDFParameters(ikm, salt, info)) }
    return ByteArray(size).also { generator.generateBytes(it, 0, size) }
  }

  fun gcm(key: ByteArray, data: ByteArray, aad: ByteArray?): ByteArray {
    val iv = random(IV_LEN)
    return iv + gcm(key, data, aad, iv)
  }

  fun gcm(key: ByteArray, data: ByteArray, aad: ByteArray?, iv: ByteArray): ByteArray =
    crypt(true, key, data, aad, iv)

  fun openGcm(key: ByteArray, packet: ByteArray, aad: ByteArray?): ByteArray {
    require(packet.size >= IV_LEN + TAG_LEN)
    return openGcm(key, packet.copyOfRange(IV_LEN, packet.size), aad, packet.copyOfRange(0, IV_LEN))
  }

  fun openGcm(key: ByteArray, packet: ByteArray, aad: ByteArray?, iv: ByteArray): ByteArray {
    require(packet.size >= TAG_LEN)
    return crypt(false, key, packet, aad, iv)
  }

  fun eciesEncrypt(server: ByteArray, data: ByteArray, eph: X25519KeyPair = x25519(), nonce: ByteArray = random(NONCE_LEN)): ByteArray {
    require(nonce.size == NONCE_LEN)
    val material = hkdf(eph.agree(server), null, nonce, 32)
    return nonce + eph.publicKey + gcm(material.copyOfRange(0, 16), data, null, material.copyOfRange(16, 32))
  }

  fun eciesDecrypt(key: X25519KeyPair, packet: ByteArray): ByteArray {
    require(packet.size >= NONCE_LEN + 32 + TAG_LEN)
    val nonce = packet.copyOfRange(0, NONCE_LEN)
    val publicKey = packet.copyOfRange(NONCE_LEN, NONCE_LEN + 32)
    val material = hkdf(key.agree(publicKey), null, nonce, 32)
    return openGcm(material.copyOfRange(0, 16), packet.copyOfRange(NONCE_LEN + 32, packet.size), null, material.copyOfRange(16, 32))
  }

  fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
    if (publicKey.size != SIGN_KEY_LEN || publicKey.first() != 4.toByte() || signature.size != S_LEN) return false
    return try {
      val domain = domain("secp256r1")
      val key = ECPublicKeyParameters(domain.curve.decodePoint(publicKey), domain)
      val digest = SHA256Digest()
      digest.update(message, 0, message.size)
      val hash = ByteArray(digest.digestSize)
      digest.doFinal(hash, 0)
      val signer = ECDSASigner().apply { init(false, key) }
      signer.verifySignature(hash, BigInteger(1, signature.copyOfRange(0, 32)), BigInteger(1, signature.copyOfRange(32, 64)))
    } catch (_: IllegalArgumentException) {
      false
    }
  }

  fun c1(c0: ByteArray, uid: ByteArray): ByteArray {
    require(c0.size == C0_LEN && uid.size == UID_LEN)
    return c0 + uid
  }

  fun openC2(ephY: X25519KeyPair, packet: ByteArray, signingKey: ByteArray): VerifiedC2 {
    if (packet.size < 32 + IV_LEN + TAG_LEN + UID_LEN + NONCE_LEN + S_LEN) malformed("C2")
    val z = packet.copyOfRange(0, 32)
    val shared = try {
      ephY.agree(z)
    } catch (_: IllegalStateException) {
      malformed("C2.Z")
    }
    val wk1 = hkdf(shared, WORK_KEY_1.encodeToByteArray(), null, 16)
    val plain = openGcm(wk1, packet.copyOfRange(32, packet.size), z)
    if (plain.size < UID_LEN + NONCE_LEN + S_LEN) malformed("C2")
    val message = plain.copyOfRange(0, plain.size - S_LEN)
    val signature = plain.copyOfRange(message.size, plain.size)
    if (!verify(signingKey, message, signature)) throw ProtocolException("C2_SIGNATURE", Problem.PROTOCOL)
    return VerifiedC2(message, message.copyOfRange(0, UID_LEN), signature,
      message.copyOfRange(message.size - NONCE_LEN, message.size), hkdf(shared, message, null, 16))
  }

  fun c3(ephY: X25519KeyPair, tagPublic: ByteArray, bindBaseTime: Long, uid: ByteArray, s2: ByteArray, ephP: P224KeyPair): ByteArray {
    require(uid.size == UID_LEN && s2.size == S_LEN && ephP.publicKey.size == PUBLIC_KEY_224)
    val wkTO = hkdf(ephY.agree(tagPublic), WORK_KEY_2.encodeToByteArray(), null, 16)
    return gcm(wkTO, le64(bindBaseTime) + uid + s2 + ephP.publicKey, ephY.publicKey)
  }

  fun openC4(master: ByteArray, fid: String, c4: ByteArray, nonce: ByteArray): ByteArray {
    require(c4.size == C4_LEN || c4.size == C4_MIN_LEN)
    require(nonce.size == NONCE_LEN)
    val key = hkdf(master, (fid + TAG_OWNER_PAIRING_VERIFY_KEY).encodeToByteArray(), null, 16)
    val plain = openGcm(key, c4, nonce)
    if (!plain.takeLast(2).toByteArray().contentEquals(byteArrayOf(0x30, 0x30))) {
      throw ProtocolException("C4_STATUS", Problem.PROTOCOL)
    }
    return plain
  }

  fun c5(c4c5: ByteArray, count: Int): ByteArray {
    if (c4c5.size != c4c5Length(count)) malformed("C4C5.length")
    return c4c5.copyOfRange(c4c5.size - C5_LEN, c4c5.size)
  }

  fun longKey(master: ByteArray, fid: String, n: ByteArray, r: ByteArray, period: Int): ByteArray =
    hkdf(master, fid.encodeToByteArray() + n + r + LONG_PERIOD_KEY.encodeToByteArray() + le32(period), null, 16)

  private fun crypt(encrypt: Boolean, key: ByteArray, data: ByteArray, aad: ByteArray?, iv: ByteArray): ByteArray {
    require(key.size == 16 && iv.size == IV_LEN)
    val cipher = GCMBlockCipher.newInstance(AESEngine.newInstance())
    cipher.init(encrypt, AEADParameters(KeyParameter(key), 128, iv, aad))
    val output = ByteArray(cipher.getOutputSize(data.size))
    val processed = cipher.processBytes(data, 0, data.size, output, 0)
    try {
      cipher.doFinal(output, processed)
    } catch (_: InvalidCipherTextException) {
      throw ProtocolException("GCM_AUTH", Problem.PROTOCOL)
    }
    return output
  }

  private fun random(size: Int): ByteArray = ByteArray(size).also(randomness::nextBytes)
  private fun domain(name: String) = SECNamedCurves.getByName(name).let { ECDomainParameters(it.curve, it.g, it.n, it.h) }

  companion object {
    const val C0_LEN = 262
    const val C3_Y_LEN = 524
    const val C4_LEN = 110
    const val C4_MIN_LEN = 107
    const val C5_LEN = 80
    const val NONCE_LEN = 32
    const val UID_LEN = 20
    const val SN_LEN = 22
    const val S_LEN = 64
    const val SIGN_KEY_LEN = 65
    const val PUBLIC_KEY_224 = 57
    const val PRIVATE_KEY_224 = 28
    const val IV_LEN = 16
    const val TAG_LEN = 16
    const val PERIOD_MS = 900_000L

    const val WORK_KEY_1 = "workkey1"
    const val WORK_KEY_2 = "workkey2"
    const val TAG_OWNER_PAIRING_VERIFY_KEY = "TagOwnerPairingVerifyKey"
    const val UPDATE_VERIFY_KEY = "UpdateVerifyKey"
    const val PAIRING_RESPONSE_M_TO_OWNER = "pairingResponseMToOwner"
    const val LONG_PERIOD = "LongPeriod"
    const val LONG_PERIOD_KEY = "LongPeriodKey"
    const val SHORT_PERIOD = "ShortPeriod"

    val keySizePub get() = intArrayOf(57, 57, 65, 65, 32)
    val keySizePrv get() = intArrayOf(28, 28, 32, 32, 32)
    fun c4c5Length(count: Int): Int {
      require(count > 0)
      return (if (count > 1) 22 else 0) + C4_LEN + (count - 1) * C4_MIN_LEN + 32
    }

    fun period(now: Long, bindTime: Long): Int = (Math.floorDiv(now - bindTime, PERIOD_MS)).toInt()
    fun bindBaseTime(now: Long, pairingTime: Long?) =
      if (pairingTime == null) now else pairingTime + Math.floorDiv(now - pairingTime, PERIOD_MS) * PERIOD_MS
    private fun le64(value: Long) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array()
    private fun le32(value: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
  }
}

class VerifiedC2(val signed: ByteArray, val uid: ByteArray, val signature: ByteArray, val random: ByteArray, val masterOs: ByteArray)
