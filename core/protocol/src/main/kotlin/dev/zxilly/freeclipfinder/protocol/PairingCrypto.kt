package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import java.math.BigInteger
import java.security.SecureRandom
import kotlinx.io.readByteArray
import org.bouncycastle.asn1.sec.SECNamedCurves
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.generators.ECKeyPairGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECKeyGenerationParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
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
    fun x25519(privateKey: ByteArray? = null) = X25519KeyPair(
        privateKey?.let {
            require(it.size == 32)
            X25519PrivateKeyParameters(it)
        }
            ?: X25519PrivateKeyParameters(randomness)
    )

    fun p224(): P224KeyPair {
        val domain = domain("secp224r1")
        val generator = ECKeyPairGenerator().apply { init(ECKeyGenerationParameters(domain, randomness)) }
        val pair = generator.generateKeyPair()
        return P224KeyPair(
            BigIntegers.asUnsignedByteArray(PRIVATE_KEY_224, (pair.private as ECPrivateKeyParameters).d),
            (pair.public as ECPublicKeyParameters).q.getEncoded(false)
        )
    }

    fun hkdf(ikm: ByteArray, salt: ByteArray?, info: ByteArray?, size: Int): ByteArray {
        val generator = HKDFBytesGenerator(SHA256Digest()).apply { init(HKDFParameters(ikm, salt, info)) }
        return ByteArray(size).also { generator.generateBytes(it, 0, size) }
    }

    fun gcm(key: ByteArray, data: ByteArray, aad: ByteArray?): ByteArray {
        val iv = random(IV_LEN)
        return GcmEnvelope(iv, gcm(key, data, aad, iv)).serialize()
    }

    fun gcm(key: ByteArray, data: ByteArray, aad: ByteArray?, iv: ByteArray): ByteArray = crypt(true, key, data, aad, iv)

    fun openGcm(key: ByteArray, packet: ByteArray, aad: ByteArray?): ByteArray {
        val envelope = GcmEnvelope.parse(packet)
        return openGcm(key, envelope.authenticatedCiphertext, aad, envelope.iv)
    }

    fun openGcm(key: ByteArray, packet: ByteArray, aad: ByteArray?, iv: ByteArray): ByteArray {
        require(packet.size >= TAG_LEN)
        return crypt(false, key, packet, aad, iv)
    }

    fun eciesEncrypt(server: ByteArray, data: ByteArray, eph: X25519KeyPair = x25519(), nonce: ByteArray = random(NONCE_LEN)): ByteArray {
        require(nonce.size == NONCE_LEN)
        val material = hkdf(eph.agree(server), null, nonce, 32)
        val fields = material.wireSource()
        val ciphertext = gcm(fields.readByteArray(16), data, null, fields.readByteArray(16))
        return EciesEnvelope(nonce, eph.publicKey, ciphertext).serialize()
    }

    fun eciesDecrypt(key: X25519KeyPair, packet: ByteArray): ByteArray {
        val envelope = EciesEnvelope.parse(packet)
        val material = hkdf(key.agree(envelope.ephemeralPublic), null, envelope.nonce, 32)
        val fields = material.wireSource()
        return openGcm(fields.readByteArray(16), envelope.authenticatedCiphertext, null, fields.readByteArray(16))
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
            val scalars = signature.wireSource()
            signer.verifySignature(hash, BigInteger(1, scalars.readByteArray(32)), BigInteger(1, scalars.readByteArray(32)))
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun c1(nonce: ByteArray, y: ByteArray, c0: ByteArray): ByteArray = C1Body(nonce, y, c0).serialize()

    fun openC2(ephY: X25519KeyPair, packet: ByteArray, signingKey: ByteArray): VerifiedC2 {
        val envelope = C2Envelope.parse(packet)
        val z = envelope.publicZ
        val shared = try {
            ephY.agree(z)
        } catch (_: IllegalStateException) {
            malformed("C2.Z")
        }
        val wk1 = hkdf16(shared, WORK_KEY_1.encodeToByteArray())
        val body = C2Body.parse(openGcm(wk1, envelope.encryptedBody, z))
        if (!verify(signingKey, body.signed, body.signature)) throw ProtocolException("C2_SIGNATURE", Problem.PROTOCOL)
        val signed = C2Signed.parse(body.signed, body.count)
        val fids = signed.fids.map { bytes ->
            val fid = bytes.decodeToString()
            if (fid.isBlank() || !fid.encodeToByteArray().contentEquals(bytes) || fid.any(Char::isISOControl)) malformed("C2.fid")
            fid
        }
        if (fids.distinct().size != body.count) malformed("C2.fids")
        val tagPublic = signed.tagPublic
        val sharedYx = try {
            ephY.agree(tagPublic)
        } catch (_: IllegalStateException) {
            malformed("C2.Xpub")
        }
        return VerifiedC2(
            body.signed,
            signed.uid,
            body.signature,
            fids,
            tagPublic,
            signed.random,
            hkdf16(shared, body.signed),
            sharedYx
        )
    }

    fun masterTag(c2: VerifiedC2, fid: String, componentType: Int): ByteArray {
        require(fid in c2.fids)
        val salt = PairingSalts.owner(c2.signed, fid.takeIf { componentType == 1 })
        return hkdf16(c2.sharedYx, salt)
    }

    fun c3(ephY: X25519KeyPair, c2: VerifiedC2, pairingTime: Long, ephP: P224KeyPair): ByteArray {
        require(ephP.publicKey.size == PUBLIC_KEY_224)
        val wkTO = hkdf16(c2.sharedYx, WORK_KEY_2.encodeToByteArray())
        val y = ephY.publicKey
        val origin = C3Body(pairingTime, c2.signed, c2.signature, ephP.publicKey).serialize()
        val payload = C3Envelope(gcm(wkTO, origin, y), y).serialize()
        check(payload.size == C3_Y_LEN + (c2.fids.size - 1) * C2Body.BYTES_PER_FID)
        return payload
    }

    fun openC4C5(master: ByteArray, fid: String, fids: List<String>, envelope: ByteArray, nonce: ByteArray): VerifiedC4C5 {
        require(nonce.size == NONCE_LEN)
        val messages = C4C5Envelope.parse(envelope, fids.size)
        val key = hkdf16(master, PairingSalts.verify(fid))
        val body = C4Body.parse(openGcm(key, messages.encryptedC4, nonce), fids.size)
        if (!body.label.contentEquals(PAIRING_RESPONSE_M_TO_OWNER.encodeToByteArray())) malformed("C4.label")
        if (body.firstStatus != 0x30 || body.secondStatus != 0x30) {
            throw ProtocolException("C4_STATUS", Problem.PROTOCOL)
        }
        if (fids.size > 1 && fids.indices.any { !body.fids[it].contentEquals(fids[it].encodeToByteArray()) }) {
            malformed("C4.fids")
        }
        return VerifiedC4C5(body.keys, messages.c5)
    }

    fun combine224(phone: P224KeyPair, accessory: P224KeyPair): P224KeyPair {
        val domain = domain("secp224r1")
        return try {
            val phonePoint = domain.curve.decodePoint(phone.publicKey)
            val tagPoint = domain.validatePublicPoint(domain.curve.decodePoint(accessory.publicKey))
            val publicKey = domain.validatePublicPoint(phonePoint.add(tagPoint)).getEncoded(false)
            val phoneScalar = domain.validatePrivateScalar(BigInteger(1, phone.privateKey))
            val tagScalar = domain.validatePrivateScalar(BigInteger(1, accessory.privateKey))
            val privateKey = domain.validatePrivateScalar(phoneScalar.add(tagScalar).mod(domain.n))
            P224KeyPair(BigIntegers.asUnsignedByteArray(PRIVATE_KEY_224, privateKey), publicKey)
        } catch (_: IllegalArgumentException) {
            malformed("C4.P224")
        }
    }

    fun longKey(master: ByteArray, fid: String, n: ByteArray, r: ByteArray, period: Int): ByteArray {
        require(master.size == 16 && n.size == NONCE_LEN && r.size == NONCE_LEN && period > 0)
        var key = hkdf16(master, PairingSalts.initialLongKey(fid, n, r))
        for (index in 2..period) {
            val previous = key
            key = hkdf16(master, PairingSalts.nextLongKey(fid, previous, index))
            previous.fill(0)
        }
        return key
    }

    private fun hkdf16(ikm: ByteArray, salt: ByteArray) = hkdf(ikm, salt, null, 16)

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
            return (if (count > 1) 22 else 0) + C4_LEN + (count - 1) * C4_MIN_LEN + 112
        }

        fun period(now: Long, pairingTime: Long): Int {
            val value = (now - pairingTime) / PERIOD_MS + 1
            if (value !in 1..Int.MAX_VALUE.toLong()) malformed("pairingTime")
            return value.toInt()
        }
        fun bindBaseTime(now: Long, pairingTime: Long?) = if (pairingTime == null) now else pairingTime + (now - pairingTime) / PERIOD_MS * PERIOD_MS
    }
}

class VerifiedC2(
    val signed: ByteArray,
    val uid: ByteArray,
    val signature: ByteArray,
    val fids: List<String>,
    val tagPublic: ByteArray,
    val random: ByteArray,
    val masterOs: ByteArray,
    internal val sharedYx: ByteArray
)

class VerifiedC4C5(val keys: List<P224KeyPair>, val c5: ByteArray)
