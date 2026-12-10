package dev.zxilly.freeclipfinder.ui.settings

import com.google.zxing.BarcodeFormat
import com.google.zxing.DecodeHintType
import com.google.zxing.qrcode.QRCodeReader
import dev.zxilly.freeclipfinder.model.PairingKey
import dev.zxilly.freeclipfinder.protocol.PairingCrypto
import dev.zxilly.freeclipfinder.protocol.PairingKeyTransfer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class PairingKeyQrTest {
    @Test
    fun encodesAndDecodesCompactThreeFidQrCodeWithPaddedRowStride() {
        val crypto = PairingCrypto()
        val n = ByteArray(32) { (it + 3).toByte() }
        val r = ByteArray(32) { (it + 37).toByte() }
        val uid = ByteArray(20) { (it + 71).toByte() }
        val mkOs = ByteArray(16) { (it + 97).toByte() }
        val keys = List(3) { index ->
            val pair = crypto.p224()
            PairingKey(
                fid = "0123456789ABCDEF01234$index",
                sn = "0123456789ABCDEF012340",
                mac = "AA:BB:CC:DD:EE:FF",
                mkTO = ByteArray(16) { (it + index * 13).toByte() },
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
                ownerId = "user-a"
            )
        }
        val payload = PairingKeyTransfer.encode(keys)
        val matrix = encodePairingKeyQrMatrix(payload)
        // QR Version <= 13 (69 modules + 4 margin = 73) vs old Version 22 (109)
        assertTrue("Expected compact QR width <= 77, got ${matrix.width}", matrix.width <= 77)

        val decodedText = decodeSyntheticFrame(payload)
        assertEquals(payload, decodedText)
        val restored = PairingKeyTransfer.decode(decodedText!!, ownerId = "user-b")
        assertEquals(3, restored.size)
        assertEquals("user-b", restored[0].ownerId)
        for (i in keys.indices) {
            assertArrayEquals(keys[i].keyP, restored[i].keyP)
            assertArrayEquals(keys[i].skc, restored[i].skc)
        }
    }

    @Test
    fun decodesAxisAlignedQrWhenFinderDetectionFails() {
        // Fixed synthetic data, not a pairing export or a real device identity.
        val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"
        val random = Random(5)
        val payload = buildString {
            append("FIXTURE:")
            while (length < 425) append(alphabet[random.nextInt(alphabet.length)])
        }
        assertEquals(payload, decodeSyntheticFrame(payload))
    }

    private fun decodeSyntheticFrame(payload: String): String? {
        val matrix = encodePairingKeyQrMatrix(payload)
        val scale = 4
        val width = matrix.width * scale
        val height = matrix.height * scale
        val rowStride = width + 64
        val luma = ByteArray(rowStride * height) { 0xFF.toByte() }
        for (y in 0 until height) {
            for (x in 0 until width) {
                luma[y * rowStride + x] = if (matrix.get(x / scale, y / scale)) 0x10.toByte() else 0xF0.toByte()
            }
        }

        val hints = mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true
        )
        return decodePairingKeyQrLuma(QRCodeReader(), luma, rowStride, width, height, hints)
    }
}
