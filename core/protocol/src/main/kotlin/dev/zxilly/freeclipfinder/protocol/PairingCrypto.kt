package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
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
        // libfncrypto-kit-616.so consultEcdhKey uses RFC 7748 little-endian public keys,
        // but exports the ECDH shared secret with mbedtls_mpi_write_binary (big-endian).
        val secret = ByteArray(32).also { key.generateSecret(X25519PublicKeyParameters(publicKey), it, 0) }
        if (secret.all { it == 0.toByte() }) throw IllegalStateException("Zero X25519 shared secret")
        return secret.reversedArray()
    }
}

class P224KeyPair(val privateKey: ByteArray, val publicKey: ByteArray)

class ShortPeriodRoll(
    val period: Int,
    val publicKey: ByteArray,
    val publicKeyPrefix: ByteArray,
    val longKey: ByteArray,
    val previous: PreviousRoll?
) {
    fun clear() {
        longKey.fill(0)
        previous?.shortToken?.fill(0)
        previous?.longKey?.fill(0)
        previous?.longToken?.fill(0)
    }
}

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

    fun p224PublicFromPrivate(privateKey: ByteArray): ByteArray {
        if (privateKey.size != PRIVATE_KEY_224) malformed("P224.sk")
        val domain = domain("secp224r1")
        return try {
            val scalar = domain.validatePrivateScalar(BigInteger(1, privateKey))
            domain.validatePublicPoint(domain.g.multiply(scalar)).normalize().getEncoded(false)
        } catch (_: IllegalArgumentException) {
            malformed("P224.sk")
        }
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
        // libfncrypto FindNetworkKeyAlgUtils.hkdf(ikm, info, salt, len) maps arg3 -> mbedtls salt, arg2 -> mbedtls info.
        // eciesEncryptX calls hkdf(shared, null, random32, 32): salt = nonce, info = null.
        val material = hkdf(eph.agree(server), nonce, null, 32)
        val fields = material.wireSource()
        val ciphertext = gcm(fields.readByteArray(16), data, null, fields.readByteArray(16))
        return EciesEnvelope(nonce, eph.publicKey, ciphertext).serialize()
    }

    fun eciesDecrypt(key: X25519KeyPair, packet: ByteArray): ByteArray {
        val envelope = EciesEnvelope.parse(packet)
        val material = hkdf(key.agree(envelope.ephemeralPublic), envelope.nonce, null, 32)
        val fields = material.wireSource()
        return openGcm(fields.readByteArray(16), envelope.authenticatedCiphertext, null, fields.readByteArray(16))
    }

    /** Matches libfncrypto consultEcdhKey(sk28, pub57, SECP224R1): 28-byte big-endian X coordinate. */
    fun p224Agree(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
        require(privateKey.size == PRIVATE_KEY_224 && publicKey.size == PUBLIC_KEY_224 && publicKey[0] == 4.toByte())
        val domain = domain("secp224r1")
        return try {
            val scalar = domain.validatePrivateScalar(BigInteger(1, privateKey))
            val point = domain.validatePublicPoint(domain.curve.decodePoint(publicKey))
            val shared = domain.validatePublicPoint(point.multiply(scalar)).normalize()
            BigIntegers.asUnsignedByteArray(PRIVATE_KEY_224, shared.affineXCoord.toBigInteger())
        } catch (_: IllegalArgumentException) {
            malformed("ECDH.P224")
        }
    }

    /** Matches FNCrypto.decryptTag / eciesDecrypt for Find Network offline location payloads. */
    fun decryptOfflineLocation(
        privateKey: ByteArray,
        pubKeyHashHex: String,
        tagB64: String,
        tmpPubB64: String,
        encLocationB64: String
    ): String {
        require(privateKey.size == PRIVATE_KEY_224)
        val decoder = Base64.getDecoder()
        val tag = runCatching { decoder.decode(tagB64) }.getOrElse { malformed("location.tag") }
        val tmpPub = runCatching { decoder.decode(tmpPubB64) }.getOrElse { malformed("location.tmpPub") }
        val enc = runCatching { decoder.decode(encLocationB64) }.getOrElse { malformed("location.enc") }
        if (enc.size <= 16 || tag.size != TAG_LEN || tmpPub.size != PUBLIC_KEY_224) malformed("location.cipher")
        val salt = enc.copyOfRange(0, 16)
        val ciphertextWithTag = enc.copyOfRange(16, enc.size) + tag
        val shared = p224Agree(privateKey, tmpPub)
        val info = wireHex(pubKeyHashHex, "pubKeyHash", 32)
        val material = hkdf(shared, salt, info, shared.size)
        val aesKey = material.copyOfRange(0, 16)
        val iv = material.copyOfRange(16, 28)
        return try {
            openGcm(aesKey, ciphertextWithTag, tmpPub, iv).decodeToString()
        } finally {
            shared.fill(0)
            material.fill(0)
            aesKey.fill(0)
            iv.fill(0)
        }
    }

    /** Matches FNCrypto.encryptTag / eciesEncrypt (used in unit tests to verify offline decryption). */
    fun encryptOfflineLocation(
        publicKey: ByteArray,
        plaintext: String,
        eph: P224KeyPair = p224(),
        salt: ByteArray = random(16)
    ): Triple<String, String, String> {
        require(publicKey.size == PUBLIC_KEY_224 && salt.size == 16)
        val shared = p224Agree(eph.privateKey, publicKey)
        val info = MessageDigest.getInstance("SHA-256").digest(publicKey.copyOfRange(1, 29))
        val material = hkdf(shared, salt, info, shared.size)
        val aesKey = material.copyOfRange(0, 16)
        val iv = material.copyOfRange(16, 28)
        val ctAndTag = gcm(aesKey, plaintext.encodeToByteArray(), eph.publicKey, iv)
        val ct = ctAndTag.copyOfRange(0, ctAndTag.size - TAG_LEN)
        val tag = ctAndTag.copyOfRange(ctAndTag.size - TAG_LEN, ctAndTag.size)
        val encoder = Base64.getEncoder()
        return Triple(
            encoder.encodeToString(tag),
            encoder.encodeToString(eph.publicKey),
            encoder.encodeToString(salt + ct)
        )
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
        val orderedKeys = if (fids.size == 1) {
            body.keys
        } else {
            val decodedFids = body.fids.map { it.decodeToString() }
            if (decodedFids.distinct().size != fids.size || decodedFids.toSet() != fids.toSet()) {
                malformed("C4.fids")
            }
            val byFid = decodedFids.zip(body.keys).toMap()
            fids.map(byFid::getValue)
        }
        return VerifiedC4C5(orderedKeys, messages.c5)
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

    /** Matches libfncrypto FindNetworkKeyAlgUtils.upgradeShareK: R = (t mod n) * P on secp224r1. */
    fun upgradeShareK(token: ByteArray, publicKey: ByteArray): ByteArray {
        require(publicKey.size == PUBLIC_KEY_224)
        val domain = domain("secp224r1")
        val scalar = BigInteger(1, token).mod(domain.n)
        if (scalar <= BigInteger.ONE) malformed("KeyRoll.t")
        return try {
            val point = domain.validatePublicPoint(domain.curve.decodePoint(publicKey))
            domain.validatePublicPoint(point.multiply(scalar)).getEncoded(false)
        } catch (_: IllegalArgumentException) {
            malformed("KeyRoll.P224")
        }
    }

    /** Matches libfncrypto FindNetworkKeyAlgUtils.upgradeSecretKey: d' = ((t mod n) * d) mod n on secp224r1. */
    fun upgradeSecretKey(token: ByteArray, privateKey: ByteArray): ByteArray {
        require(privateKey.size == PRIVATE_KEY_224)
        val domain = domain("secp224r1")
        val scalar = BigInteger(1, token).mod(domain.n)
        if (scalar <= BigInteger.ONE) malformed("KeyRoll.t")
        return try {
            val base = domain.validatePrivateScalar(BigInteger(1, privateKey))
            val upgraded = domain.validatePrivateScalar(scalar.multiply(base).mod(domain.n))
            BigIntegers.asUnsignedByteArray(PRIVATE_KEY_224, upgraded)
        } catch (_: IllegalArgumentException) {
            malformed("KeyRoll.sk")
        }
    }

    /** Matches PairingKeysBase.getBroadcastPublicSecretKey + RotateDataAssemble.getNextRotateKeyData. */
    fun shortPeriodRoll(
        basicPublicKey: ByteArray,
        master: ByteArray,
        fid: String,
        n: ByteArray,
        r: ByteArray,
        period: Int
    ): ShortPeriodRoll {
        require(basicPublicKey.size == PUBLIC_KEY_224 && master.size == 16 && n.size == NONCE_LEN && r.size == NONCE_LEN && period > 0)
        val vkTO2 = hkdf16(master, PairingSalts.updateVerify(fid))
        val ikmT = basicPublicKey + vkTO2
        try {
            var token = hkdf(ikmT, null, PairingSalts.initialPeriodToken(fid, n, r, SHORT_PERIOD), 32)
            var ltk = hkdf16(master, PairingSalts.initialLongKey(fid, n, r))
            var prevToken: ByteArray? = null
            var prevLtk: ByteArray? = null
            for (index in 2..period) {
                val nextToken = hkdf(ikmT, null, PairingSalts.nextPeriodToken(fid, token, SHORT_PERIOD, index), 32)
                val nextLtk = hkdf16(master, PairingSalts.nextLongKey(fid, ltk, index))
                if (index == period) {
                    prevToken = token
                    prevLtk = ltk
                } else {
                    token.fill(0)
                    ltk.fill(0)
                }
                token = nextToken
                ltk = nextLtk
            }
            val pPeriod = upgradeShareK(token, basicPublicKey)
            token.fill(0)
            val prefix = publicKeyPrefix(pPeriod)
            val previous = if (period > 1) {
                val longPeriods = period / SHORT_PERIODS_PER_DAY
                val longToken = if (longPeriods >= 1) {
                    longPeriodToken(ikmT, fid, n, r, longPeriods)
                } else {
                    ByteArray(0)
                }
                PreviousRoll(checkNotNull(prevToken), checkNotNull(prevLtk), longToken)
            } else {
                null
            }
            return ShortPeriodRoll(period, pPeriod, prefix, ltk, previous)
        } finally {
            vkTO2.fill(0)
            ikmT.fill(0)
        }
    }

    private fun longPeriodToken(ikmT: ByteArray, fid: String, n: ByteArray, r: ByteArray, index: Int): ByteArray {
        var token = hkdf(ikmT, null, PairingSalts.initialPeriodToken(fid, n, r, LONG_PERIOD), 32)
        for (j in 2..index) {
            val previous = token
            token = hkdf(ikmT, null, PairingSalts.nextPeriodToken(fid, previous, LONG_PERIOD, j), 32)
            previous.fill(0)
        }
        return token
    }

    /**
     * Derives daily long-period (keyType=1) and short-period (keyType=0) public key hashes
     * and corresponding P-224 private keys.
     *
     * Note: Accessories that do not receive periodic HMS GATT key-roll commands remain on their
     * initial post-pairing short-period index (`i = 1..6`) while nearby/connected, or advance
     * periodically when separated. Including both `1..6` and a recent window around `currentI`
     * ensures reports are found in both regimes.
     */
    fun deriveOfflineKeys(
        basicPublicKey: ByteArray,
        basicSecretKey: ByteArray,
        master: ByteArray,
        fid: String,
        n: ByteArray,
        r: ByteArray,
        pairingTime: Long,
        now: Long,
        shortLookbackPeriods: Int = 16,
        hintShortPeriod: Int? = null
    ): List<OfflineDerivedKey> {
        require(basicPublicKey.size == PUBLIC_KEY_224 && basicSecretKey.size == PRIVATE_KEY_224 && master.size == 16)
        val vkTO2 = hkdf16(master, PairingSalts.updateVerify(fid))
        val ikmT = basicPublicKey + vkTO2
        val dateFormat = SimpleDateFormat("yyyyMMdd", Locale.US)
        val out = mutableListOf<OfflineDerivedKey>()
        try {
            val currentJ = (((now - pairingTime).coerceAtLeast(0L)) / DAY_MS).toInt() + 1
            val startJ = (currentJ - 11).coerceAtLeast(1)
            val endJ = currentJ + 3
            var longToken = hkdf(ikmT, null, PairingSalts.initialPeriodToken(fid, n, r, LONG_PERIOD), 32)
            for (j in 1..endJ) {
                if (j > 1) {
                    val prev = longToken
                    longToken = hkdf(ikmT, null, PairingSalts.nextPeriodToken(fid, prev, LONG_PERIOD, j), 32)
                    prev.fill(0)
                }
                if (j in startJ..endJ) {
                    val pub = upgradeShareK(longToken, basicPublicKey)
                    val priv = upgradeSecretKey(longToken, basicSecretKey)
                    out += OfflineDerivedKey(
                        keyType = 1,
                        period = j,
                        pubKeyHash = pubKeyHash(pub),
                        firstSixByte = publicKeyPrefix(pub).toUpperHex(),
                        createTime = dateFormat.format(Date(pairingTime + (j - 1).toLong() * DAY_MS)),
                        privateKey = priv
                    )
                }
            }
            longToken.fill(0)

            val currentI = (((now - pairingTime).coerceAtLeast(0L)) / PERIOD_MS).toInt() + 1
            val hintRange = hintShortPeriod?.takeIf { it > 0 }?.let { h ->
                (h - 2).coerceAtLeast(1)..(h + HINT_SHORT_LOOKAHEAD)
            }
            val recentRange = if (currentI <= 3_000) {
                (currentI - shortLookbackPeriods).coerceAtLeast(1)..(currentI + 2)
            } else {
                null
            }
            val maxShortI = listOfNotNull(
                INITIAL_SHORT_KEY_PROBE,
                hintRange?.last,
                recentRange?.last
            ).maxOrNull() ?: 0
            if (maxShortI > 0) {
                var shortToken = hkdf(ikmT, null, PairingSalts.initialPeriodToken(fid, n, r, SHORT_PERIOD), 32)
                for (i in 1..maxShortI) {
                    if (i > 1) {
                        val prev = shortToken
                        shortToken = hkdf(ikmT, null, PairingSalts.nextPeriodToken(fid, prev, SHORT_PERIOD, i), 32)
                        prev.fill(0)
                    }
                    val wanted = i <= INITIAL_SHORT_KEY_PROBE ||
                        (hintRange != null && i in hintRange) ||
                        (recentRange != null && i in recentRange)
                    if (wanted) {
                        val pub = upgradeShareK(shortToken, basicPublicKey)
                        val priv = upgradeSecretKey(shortToken, basicSecretKey)
                        out += OfflineDerivedKey(
                            keyType = 0,
                            period = i,
                            pubKeyHash = pubKeyHash(pub),
                            firstSixByte = publicKeyPrefix(pub).toUpperHex(),
                            createTime = dateFormat.format(Date(pairingTime + ((i - 1) / SHORT_PERIODS_PER_DAY).toLong() * DAY_MS)),
                            privateKey = priv
                        )
                    }
                }
                shortToken.fill(0)
            }
            return out
        } finally {
            vkTO2.fill(0)
            ikmT.fill(0)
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

    /** Matches FindNetworkKeyAlgUtils.hkdf(ikm, info) -> hkdf(ikm, info, salt=null, len=16). */
    private fun hkdf16(ikm: ByteArray, info: ByteArray) = hkdf(ikm, null, info, 16)

    private fun crypt(encrypt: Boolean, key: ByteArray, data: ByteArray, aad: ByteArray?, iv: ByteArray): ByteArray {
        require(key.size == 16 && (iv.size == IV_LEN || iv.size == GCM_SHORT_IV_LEN))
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
        const val PUBLIC_KEY_PREFIX_LEN = 6
        const val PRIVATE_KEY_224 = 28
        const val IV_LEN = 16
        const val GCM_SHORT_IV_LEN = 12
        const val TAG_LEN = 16
        const val PERIOD_MS = 900_000L
        const val DAY_MS = 86_400_000L
        const val SHORT_PERIODS_PER_DAY = 96
        const val INITIAL_SHORT_KEY_PROBE = 20
        const val HINT_SHORT_LOOKAHEAD = 32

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

        /** Matches StringUtil.subMacFromP: first 6 bytes of the P-224 X coordinate (bytes 1..6 of 04||X||Y). */
        fun publicKeyPrefix(publicKey: ByteArray): ByteArray {
            require(publicKey.size == PUBLIC_KEY_224 && publicKey[0] == 4.toByte())
            return publicKey.copyOfRange(1, 1 + PUBLIC_KEY_PREFIX_LEN)
        }

        /** Matches PairingKeysBase.key2HashX: uppercase SHA-256 hex of the 28-byte P-224 X coordinate. */
        fun pubKeyHash(publicKey: ByteArray): String {
            require(publicKey.size == PUBLIC_KEY_224 && publicKey[0] == 4.toByte())
            return MessageDigest.getInstance("SHA-256").digest(publicKey.copyOfRange(1, 29)).toUpperHex()
        }

        /** Matches ByteUtil.getMacByFirst6Byte: BLE random static address with top two bits set (0xC0). */
        fun rotatedMac(prefix: ByteArray): String {
            require(prefix.size == PUBLIC_KEY_PREFIX_LEN)
            val bytes = prefix.copyOf()
            bytes[0] = (bytes[0].toInt() or 0xC0).toByte()
            return bytes.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
        }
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

class OfflineDerivedKey(
    val keyType: Int,
    val period: Int,
    val pubKeyHash: String,
    val firstSixByte: String,
    val createTime: String,
    val privateKey: ByteArray
)
