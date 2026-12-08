package dev.zxilly.freeclipfinder.protocol

import java.math.BigInteger
import java.security.MessageDigest
import org.bouncycastle.asn1.sec.SECNamedCurves
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.HMacDSAKCalculator
import org.bouncycastle.util.BigIntegers

internal object PairingFixture {
    val fids = listOf("F000000000000000000001", "F000000000000000000002")
    val uid = ByteArray(20) { (it + 10).toByte() }
    val r = ByteArray(32) { (it + 11).toByte() }
    val nonce = ByteArray(32) { (it + 13).toByte() }
    val c5 = ByteArray(80) { (it + 111).toByte() }
    private val signerCurve = SECNamedCurves.getByName("secp256r1")
    private val signerPrivate = BigInteger.valueOf(41)
    val signPublic = signerCurve.g.multiply(signerPrivate).getEncoded(false)

    fun signedC2(tagPublic: ByteArray, fids: List<String>): ByteArray {
        val length = 244 + 151 * fids.size - 64
        return ByteArray(length).apply {
            uid.copyInto(this)
            val fidOffset = length - 64 - 22 * fids.size
            tagPublic.copyInto(this, fidOffset - 32)
            fids.forEachIndexed { index, fid -> fid.encodeToByteArray().copyInto(this, fidOffset + index * 22) }
            r.copyInto(this, length - 32)
        }
    }

    fun c2(crypto: PairingCrypto, z: X25519KeyPair, yPublic: ByteArray, v: ByteArray, signature: ByteArray = sign(v)): ByteArray {
        val wk1 = crypto.hkdf(z.agree(yPublic), "workkey1".encodeToByteArray(), null, 16)
        return z.publicKey + crypto.gcm(wk1, v + signature, z.publicKey)
    }

    fun sign(message: ByteArray): ByteArray {
        val curve = signerCurve
        val domain = ECDomainParameters(curve.curve, curve.g, curve.n, curve.h)
        val signer = ECDSASigner(HMacDSAKCalculator(SHA256Digest()))
        signer.init(true, ECPrivateKeyParameters(signerPrivate, domain))
        val result = signer.generateSignature(MessageDigest.getInstance("SHA-256").digest(message))
        return BigIntegers.asUnsignedByteArray(32, result[0]) + BigIntegers.asUnsignedByteArray(32, result[1])
    }

    fun p224(scalar: Int): P224KeyPair {
        val k = BigInteger.valueOf(scalar.toLong())
        val curve = SECNamedCurves.getByName("secp224r1")
        return P224KeyPair(BigIntegers.asUnsignedByteArray(28, k), curve.g.multiply(k).getEncoded(false))
    }

    fun c4Plain(fids: List<String>, keys: List<P224KeyPair>, status: String = "00"): ByteArray {
        val ids = if (fids.size == 1) byteArrayOf() else fids.joinToString("").encodeToByteArray()
        val prefix = "pairingResponseMToOwner".encodeToByteArray() + ids + status.encodeToByteArray()
        return keys.fold(prefix) { data, key -> data + key.publicKey + key.privateKey }
    }

    fun c4c5(crypto: PairingCrypto, master: ByteArray, fid: String, nonce: ByteArray, c4: ByteArray): ByteArray {
        val vk = crypto.hkdf(master, (fid + "TagOwnerPairingVerifyKey").encodeToByteArray(), null, 16)
        return crypto.gcm(vk, c4, nonce) + c5
    }
}
