package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.protocol.PairingCrypto.Companion.C0_LEN
import dev.zxilly.freeclipfinder.protocol.PairingCrypto.Companion.IV_LEN
import dev.zxilly.freeclipfinder.protocol.PairingCrypto.Companion.NONCE_LEN
import dev.zxilly.freeclipfinder.protocol.PairingCrypto.Companion.PRIVATE_KEY_224
import dev.zxilly.freeclipfinder.protocol.PairingCrypto.Companion.PUBLIC_KEY_224
import dev.zxilly.freeclipfinder.protocol.PairingCrypto.Companion.SN_LEN
import dev.zxilly.freeclipfinder.protocol.PairingCrypto.Companion.S_LEN
import dev.zxilly.freeclipfinder.protocol.PairingCrypto.Companion.TAG_LEN
import dev.zxilly.freeclipfinder.protocol.PairingCrypto.Companion.UID_LEN
import kotlinx.io.readByteArray
import kotlinx.io.readLongLe
import kotlinx.io.writeIntLe
import kotlinx.io.writeLongLe
import kotlinx.io.writeString

internal const val X25519_BYTES = 32

/** IV (16 B), ciphertext, authentication tag (16 B). */
internal class GcmEnvelope(val iv: ByteArray, val authenticatedCiphertext: ByteArray) {
    fun serialize() = wireBytes {
        write(iv)
        write(authenticatedCiphertext)
    }

    companion object {
        fun parse(bytes: ByteArray): GcmEnvelope {
            require(bytes.size >= IV_LEN + TAG_LEN)
            val source = bytes.wireSource()
            return GcmEnvelope(source.readByteArray(IV_LEN), source.readByteArray())
        }
    }
}

/** Nonce (32 B), ephemeral X25519 public key (32 B), ciphertext and tag. */
internal class EciesEnvelope(val nonce: ByteArray, val ephemeralPublic: ByteArray, val authenticatedCiphertext: ByteArray) {
    fun serialize() = wireBytes {
        write(nonce)
        write(ephemeralPublic)
        write(authenticatedCiphertext)
    }

    companion object {
        fun parse(bytes: ByteArray): EciesEnvelope {
            require(bytes.size >= NONCE_LEN + X25519_BYTES + TAG_LEN)
            val source = bytes.wireSource()
            return EciesEnvelope(source.readByteArray(NONCE_LEN), source.readByteArray(X25519_BYTES), source.readByteArray())
        }
    }
}

/** Nonce (32 B), Y public key (32 B), C0 (at least 262 B). */
internal class C1Body(val nonce: ByteArray, val publicY: ByteArray, val c0: ByteArray) {
    init {
        require(nonce.size == NONCE_LEN && publicY.size == X25519_BYTES && c0.size >= C0_LEN)
    }

    fun serialize() = wireBytes {
        write(nonce)
        write(publicY)
        write(c0)
    }

    companion object {
        fun parse(bytes: ByteArray): C1Body {
            require(bytes.size >= NONCE_LEN + X25519_BYTES + C0_LEN)
            val source = bytes.wireSource()
            return C1Body(source.readByteArray(NONCE_LEN), source.readByteArray(X25519_BYTES), source.readByteArray())
        }
    }
}

/** Server public key Z (32 B), three-argument GCM envelope. */
internal class C2Envelope(val publicZ: ByteArray, val encryptedBody: ByteArray) {
    fun serialize() = wireBytes {
        write(publicZ)
        write(encryptedBody)
    }

    companion object {
        fun parse(bytes: ByteArray): C2Envelope {
            if (bytes.size < X25519_BYTES + IV_LEN + TAG_LEN + C2Body.BASE_BYTES + C2Body.BYTES_PER_FID) malformed("C2")
            val source = bytes.wireSource()
            return C2Envelope(source.readByteArray(X25519_BYTES), source.readByteArray())
        }
    }
}

/** Exact signed V bytes, then the P-256 signature S2 (64 B). */
internal class C2Body(val signed: ByteArray, val signature: ByteArray, val count: Int) {
    fun serialize() = wireBytes {
        write(signed)
        write(signature)
    }

    companion object {
        const val BASE_BYTES = 244
        const val BYTES_PER_FID = 151

        fun parse(bytes: ByteArray): C2Body {
            val records = bytes.size - BASE_BYTES
            if (records < BYTES_PER_FID || records % BYTES_PER_FID != 0) malformed("C2.n_fid")
            val source = bytes.wireSource()
            return C2Body(source.readByteArray(bytes.size - S_LEN), source.readByteArray(S_LEN), records / BYTES_PER_FID)
        }
    }
}

/** UID (20 B), opaque prefix, X public key (32 B), FIDs (22 B each), opaque trailer (32 B), r (32 B). */
internal class C2Signed(
    val uid: ByteArray,
    val prefix: ByteArray,
    val tagPublic: ByteArray,
    val fids: List<ByteArray>,
    val trailer: ByteArray,
    val random: ByteArray
) {
    fun serialize() = wireBytes {
        write(uid)
        write(prefix)
        write(tagPublic)
        for (fid in fids) write(fid)
        write(trailer)
        write(random)
    }

    companion object {
        private const val TRAILER_BYTES = 32

        fun parse(bytes: ByteArray, count: Int): C2Signed {
            val source = bytes.wireSource()
            val uid = source.readByteArray(UID_LEN)
            val prefixBytes = source.size.toInt() - (X25519_BYTES + SN_LEN * count + TRAILER_BYTES + NONCE_LEN)
            if (prefixBytes < 0) malformed("C2")
            return C2Signed(
                uid,
                source.readByteArray(prefixBytes),
                source.readByteArray(X25519_BYTES),
                List(count) { source.readByteArray(SN_LEN) },
                source.readByteArray(TRAILER_BYTES),
                source.readByteArray(NONCE_LEN)
            )
        }
    }
}

/** Pairing time (LE64), V, S2 (64 B), phone P-224 public key (57 B). */
internal class C3Body(val pairingTime: Long, val signed: ByteArray, val signature: ByteArray, val publicP: ByteArray) {
    fun serialize() = wireBytes {
        writeLongLe(pairingTime)
        write(signed)
        write(signature)
        write(publicP)
    }

    companion object {
        fun parse(bytes: ByteArray): C3Body {
            require(bytes.size >= Long.SIZE_BYTES + S_LEN + PUBLIC_KEY_224)
            val source = bytes.wireSource()
            val pairingTime = source.readLongLe()
            return C3Body(
                pairingTime,
                source.readByteArray(source.size.toInt() - S_LEN - PUBLIC_KEY_224),
                source.readByteArray(S_LEN),
                source.readByteArray(PUBLIC_KEY_224)
            )
        }
    }
}

/** C3 GCM envelope, then Y public key (32 B). */
internal class C3Envelope(val encryptedBody: ByteArray, val publicY: ByteArray) {
    fun serialize() = wireBytes {
        write(encryptedBody)
        write(publicY)
    }

    companion object {
        fun parse(bytes: ByteArray): C3Envelope {
            require(bytes.size >= IV_LEN + TAG_LEN + X25519_BYTES)
            val source = bytes.wireSource()
            return C3Envelope(source.readByteArray(bytes.size - X25519_BYTES), source.readByteArray(X25519_BYTES))
        }
    }
}

/** Three-argument C4 GCM envelope, then C5 (80 B). */
internal class C4C5Envelope(val encryptedC4: ByteArray, val c5: ByteArray) {
    fun serialize() = wireBytes {
        write(encryptedC4)
        write(c5)
    }

    companion object {
        fun parse(bytes: ByteArray, count: Int): C4C5Envelope {
            if (bytes.size != PairingCrypto.c4c5Length(count)) malformed("C4C5.length")
            val source = bytes.wireSource()
            return C4C5Envelope(source.readByteArray(bytes.size - PairingCrypto.C5_LEN), source.readByteArray(PairingCrypto.C5_LEN))
        }
    }
}

/** Label (23 B), optional FIDs (22 B each for multiple FIDs), two status bytes, then P (57 B) and sk (28 B) per FID. */
internal class C4Body(
    val label: ByteArray,
    val fids: List<ByteArray>,
    val firstStatus: Int,
    val secondStatus: Int,
    val keys: List<P224KeyPair>
) {
    fun serialize() = wireBytes {
        write(label)
        for (fid in fids) write(fid)
        writeOctet(firstStatus)
        writeOctet(secondStatus)
        for (key in keys) {
            write(key.publicKey)
            write(key.privateKey)
        }
    }

    companion object {
        fun parse(bytes: ByteArray, count: Int): C4Body {
            val source = bytes.wireSource()
            val label = source.readByteArray(PairingCrypto.PAIRING_RESPONSE_M_TO_OWNER.length)
            val fids = if (count > 1) List(count) { source.readByteArray(SN_LEN) } else emptyList()
            val first = source.readOctet()
            val second = source.readOctet()
            val keys = List(count) {
                val publicKey = source.readByteArray(PUBLIC_KEY_224)
                P224KeyPair(source.readByteArray(PRIVATE_KEY_224), publicKey)
            }
            return C4Body(label, fids, first, second, keys)
        }
    }
}

internal object PairingSalts {
    fun owner(signed: ByteArray, fid: String?) = wireBytes {
        write(signed)
        if (fid != null) writeString(fid)
    }

    fun verify(fid: String) = wireBytes {
        writeString(fid)
        writeString(PairingCrypto.TAG_OWNER_PAIRING_VERIFY_KEY)
    }

    fun updateVerify(fid: String) = wireBytes {
        writeString(fid)
        writeString(PairingCrypto.UPDATE_VERIFY_KEY)
    }

    fun initialPeriodToken(fid: String, n: ByteArray, r: ByteArray, label: String) = wireBytes {
        writeString(fid)
        write(n)
        write(r)
        writeString(label)
        writeIntLe(1)
    }

    fun nextPeriodToken(fid: String, previous: ByteArray, label: String, index: Int) = wireBytes {
        writeString(fid)
        write(previous)
        writeString(label)
        writeIntLe(index)
    }

    fun initialLongKey(fid: String, n: ByteArray, r: ByteArray) = initialPeriodToken(fid, n, r, PairingCrypto.LONG_PERIOD_KEY)

    fun nextLongKey(fid: String, previous: ByteArray, period: Int) = nextPeriodToken(fid, previous, PairingCrypto.LONG_PERIOD_KEY, period)
}
