package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Battery
import dev.zxilly.freeclipfinder.model.ComponentInfo
import dev.zxilly.freeclipfinder.model.LocationResult
import dev.zxilly.freeclipfinder.model.Point
import dev.zxilly.freeclipfinder.model.ProtocolException
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    @Test
    fun loginEndpointsKeepTheExplicitDefaultPortInCasFields() {
        val endpoints = LoginEndpoints()
        assertEquals("https://id1.cloud.huawei.com/CAS/portal/login.html", endpoints.login.wireValue())
        assertEquals("https://cloud.huawei.com:443/others/login.action", endpoints.portalLogin.wireValue())
        assertEquals("https://cloud.huawei.com:443/homeTransit", endpoints.redirect.wireValue())
    }

    @Test fun partialLocationUpdatePreservesPreviousEarbudBatteries() {
        val previous = LocationResult(
            components = listOf(
                ComponentInfo("0", Battery(72, false), null),
                ComponentInfo("1", Battery(91, true), null),
                ComponentInfo("2", Battery(87, false), null)
            )
        )
        val partial = LocationResult(
            components = listOf(
                ComponentInfo("0", Battery(74, false), null),
                ComponentInfo("1", null, "2")
            )
        )
        val merged = previous.merge(partial)
        assertEquals(listOf(74, 91, 87), merged.components.map { it.battery?.percentage })
        assertEquals("2", merged.components[1].connection)
    }

    @Test fun coordinatesRoundTripAndBdFixture() {
        val wgs = Point(39.908823, 116.397470)
        val gcj = Coordinates.wgsToGcj(wgs)
        assertEquals(39.910226, gcj.latitude, 0.000002)
        assertEquals(116.403714, gcj.longitude, 0.000002)
        val recovered = Coordinates.gcjToWgs(gcj)
        assertEquals(wgs.latitude, recovered.latitude, 0.00000001)
        assertEquals(wgs.longitude, recovered.longitude, 0.00000001)
        val bd = Point(39.916566, 116.410086)
        val converted = Coordinates.bdToGcj(bd)
        assertTrue(abs(converted.latitude - gcj.latitude) < 0.00003)
        assertTrue(abs(converted.longitude - gcj.longitude) < 0.00003)
        assertEquals(wgs.latitude, Coordinates.gcjToWgs(converted).latitude, 0.00003)
        assertEquals(wgs.longitude, Coordinates.gcjToWgs(converted).longitude, 0.00003)
        val london = Point(51.5074, -0.1278)
        assertEquals(london, Coordinates.wgsToGcj(london))
        assertEquals(london, Coordinates.gcjToWgs(london))
        val boundary = Point(53.55, 110.0)
        assertEquals(boundary, Coordinates.wgsToGcj(boundary))
    }

    @Test fun fingerprintSpecificationVectorAndPadding() {
        val id = "d".repeat(84)
        val canvas = "a".repeat(40)
        val fonts = "b".repeat(40)
        val webgl = "c".repeat(40)
        val sealed = Fingerprint.seal(1700000000000, -480, canvas, fonts, webgl, id)
        assertEquals(FINGERPRINT, sealed)
        val decoded = Fingerprint.unseal(sealed)
        assertEquals(canvas, decoded["canvas"])
        assertEquals(fonts, decoded["fonts"])
        assertEquals(webgl, decoded["webgl"])
        assertEquals(id, decoded["localStorage"])
        assertEquals("-480", decoded["etz"])
        val withoutId = Fingerprint.seal(1700000000000, -480, canvas, fonts, webgl, null)
        assertTrue(withoutId.endsWith("="))
        assertFalse(Fingerprint.unseal(withoutId).containsKey("localStorage"))
        assertThrows(ProtocolException::class.java) { Fingerprint.unseal("AAAA") }
    }

    @Test fun traceIdUsesModuleEpochSecondsAndEightDigitSuffix() {
        val random = WireRandom()
        repeat(100) { assertTrue(random.trace(1700000000L).matches(Regex("01100_02_1700000000_[0-9]{8}"))) }
        assertTrue(random.reflush().matches(Regex("0\\.[0-9]{17}")))
    }

    @Test fun commandPackagesMatchTheFindNetworkHeader() {
        val detail = BleFrames.chunks(BleFrame(0x08, 0, ByteArray(0)), 23).single()
        assertEquals("3308", detail.toHex())
        assertEquals(0x08, BleFrames.decode(detail).command)
        val fields = (0..4).map { Tlv(it, ByteArray(12) { offset -> (it + offset).toByte() }) }
        val payload = BleFrames.encodeTlvs(fields)
        val frame = BleFrame(0x16, 0, payload)
        val encoded = BleFrames.encode(frame)
        assertEquals("331601000000", encoded.copyOfRange(0, 6).toHex())
        assertArrayEquals(encoded, BleFrames.chunks(frame, 512).single())
        val smallChunks = BleFrames.chunks(frame, 23)
        assertTrue(smallChunks.all { it.size <= 20 })
        val reassembledSmall = checkNotNull(smallChunks.mapNotNull(BleFrameAssembler()::accept).singleOrNull())
        assertArrayEquals(frame.payload, reassembledSmall.payload)
        assertThrows(ProtocolException::class.java) { BleFrames.chunks(frame, 9) }
        val decoded = BleFrames.decode(encoded)
        assertEquals(0x16, decoded.command)
        assertEquals(0, decoded.flags)
        val tlvs = BleFrames.decodeTlvs(decoded.payload)
        for ((expected, actual) in fields.zip(tlvs)) {
            assertEquals(expected.type, actual.type)
            assertArrayEquals(expected.value, actual.value)
        }
        assertThrows(ProtocolException::class.java) { BleFrames.decode(byteArrayOf(0x33)) }
        assertThrows(ProtocolException::class.java) { BleFrames.decode(byteArrayOf(0x33, 0x16, 0x01, 0x00, 0x00, 0x05)) }
        assertThrows(ProtocolException::class.java) { BleFrames.decodeTlvs(byteArrayOf(0, 20, 0)) }
    }

    @Test fun longTlvUsesUnsignedByteLengthsAndMergesOnlyAdjacentTypes() {
        val data = ByteArray(524) { it.toByte() }
        val fields = listOf(Tlv(0x22, data), Tlv(0x81, byteArrayOf(0x13)), Tlv(0x22, byteArrayOf(42)))
        val encoded = BleFrames.encodeTlvs(fields)
        assertEquals("22c8", encoded.copyOfRange(0, 2).toHex())
        assertEquals("22c8", encoded.copyOfRange(202, 204).toHex())
        assertEquals("227c", encoded.copyOfRange(404, 406).toHex())
        val decoded = BleFrames.decodeTlvs(encoded)
        assertEquals(listOf(0x22, 0x81, 0x22), decoded.map(Tlv::type))
        assertArrayEquals(data, decoded[0].value)
        assertArrayEquals(byteArrayOf(0x13), decoded[1].value)
        assertArrayEquals(byteArrayOf(42), decoded[2].value)
        val frame = BleFrame(0x11, 0, encoded)
        val chunks = BleFrames.chunks(frame, 512)
        assertEquals(listOf(208, 208, 138), chunks.map(ByteArray::size))
        assertEquals("331101020000", chunks[0].copyOfRange(0, 6).toHex())
        assertEquals("331101020100", chunks[1].copyOfRange(0, 6).toHex())
        assertEquals("331101020200", chunks[2].copyOfRange(0, 6).toHex())
        val joined = checkNotNull(chunks.mapNotNull(BleFrameAssembler()::accept).singleOrNull())
        assertArrayEquals(encoded, joined.payload)
        assertEquals(201, BleFrames.decodeTlvs(byteArrayOf(0x22, 201.toByte()) + ByteArray(201)).single().value.size)
        assertThrows(ProtocolException::class.java) { BleFrames.decodeTlvs(byteArrayOf(0x22, 201.toByte()) + ByteArray(200)) }
    }

    @Test fun plainConfigurationSplitsTheTlvAtEachWriteBoundary() {
        for ((mtu, valueLimit) in listOf(23 to 12, 64 to 53, 210 to 199, 211 to 200, 517 to 200)) {
            for (size in listOf(0, 1, valueLimit, valueLimit + 1, 2 * valueLimit, 715)) {
                val value = ByteArray(size) { it.toByte() }
                val payload = BleFrames.encodeTlvs(listOf(Tlv(0x22, value)))
                val chunks = BleFrames.chunks(BleFrame(0x11, 0, payload), mtu)
                val count = maxOf(1, (size + valueLimit - 1) / valueLimit)
                assertEquals("mtu=$mtu size=$size", count, chunks.size)
                for ((index, chunk) in chunks.withIndex()) {
                    val from = index * valueLimit
                    val length = minOf(valueLimit, size - from)
                    val header = byteArrayOf(0x33, 0x11, 1, (count - 1).toByte(), index.toByte(), 0, 0x22, length.toByte())
                    assertTrue(chunk.size <= minOf(mtu - 3, 208))
                    assertArrayEquals(header + value.copyOfRange(from, from + length), chunk)
                }
                val joined = chunks.mapNotNull(BleFrameAssembler()::accept).single()
                val field = BleFrames.decodeTlvs(joined.payload).single()
                assertEquals(0x22, field.type)
                assertArrayEquals(value, field.value)
            }
        }
    }

    @Test fun configurationRespectsFragmentCountAndMinimumTlvCapacity() {
        fun frames(size: Int, mtu: Int): List<ByteArray> {
            val payload = BleFrames.encodeTlvs(listOf(Tlv(0x22, ByteArray(size))))
            return BleFrames.chunks(BleFrame(0x11, 0, payload), mtu)
        }
        assertEquals(256, frames(12 * 256, 23).size)
        assertThrows(ProtocolException::class.java) { frames(12 * 256 + 1, 23) }
        assertEquals("BLE_MTU", assertThrows(ProtocolException::class.java) { frames(1, 11) }.code)
    }

    @Test fun smallMtuLeavesCiphertextAndOtherCommandsOpaque() {
        val bytes = ByteArray(45) { 0xff.toByte() }
        for (frame in listOf(BleFrame(0x11, 1, bytes), BleFrame(0x10, 0, bytes))) {
            val chunks = BleFrames.chunks(frame, 23)
            val joined = chunks.mapNotNull(BleFrameAssembler()::accept).single()
            assertArrayEquals(bytes, joined.payload)
        }
    }

    @Test fun encryptedFragmentsHaveIndexAndRoundTripAsOneGcmStream() {
        val key = ByteArray(16) { it.toByte() }
        val crypto = PairingCrypto()
        val plaintext = BleFrames.encodeTlvs(listOf(Tlv(0x27, ByteArray(460) { it.toByte() })))
        val logical = BleFrames.seal(0x19, plaintext, crypto, key)
        val chunks = BleFrames.chunks(logical, 512)
        assertEquals(listOf(208, 208, 100), chunks.map(ByteArray::size))
        assertEquals("331901020001", chunks[0].copyOfRange(0, 6).toHex())
        assertEquals("331901020101", chunks[1].copyOfRange(0, 6).toHex())
        assertEquals("331901020201", chunks[2].copyOfRange(0, 6).toHex())

        val assembler = BleFrameAssembler()
        assertNull(assembler.accept(chunks[0]))
        assertNull(assembler.accept(chunks[2]))
        val reassembled = checkNotNull(assembler.accept(chunks[1]))
        assertEquals(BleFrames.ENCRYPTED, reassembled.flags)
        assertArrayEquals(logical.payload, reassembled.payload)
        assertArrayEquals(plaintext, BleFrames.open(reassembled, crypto, key))
        assertThrows(ProtocolException::class.java) { BleFrames.open(reassembled, crypto, null) }
        val malformed = chunks[0].copyOf().apply { this[4] = 3 }
        assertThrows(ProtocolException::class.java) { BleFrameAssembler().accept(malformed) }

        for (size in 200..203) {
            val clear = ByteArray(size - 32)
            val one = BleFrames.seal(0x19, clear, crypto, key)
            val encoded = BleFrames.chunks(one, 512)
            assertEquals(if (size > 202) 2 else 1, encoded.size)
            assertEquals(6 + minOf(202, size), encoded.first().size)
            val receiver = BleFrameAssembler()
            val decoded = checkNotNull(encoded.mapNotNull(receiver::accept).singleOrNull())
            assertArrayEquals(clear, BleFrames.open(decoded, crypto, key))
        }
    }

    @Test fun receiveResultPreservesSourceCommandAndResult() {
        val result = BleFrames.result(byteArrayOf(0x13, 0x01))
        assertEquals(0x13, result.source)
        assertEquals("0x01", assertThrows(ProtocolException::class.java) { BleFrames.checkResult(result.code) }.code)
        val success = BleFrames.result(BleFrames.encodeTlvs(listOf(Tlv(0x81, byteArrayOf(0x14, 0)))))
        assertEquals(0x14, success.source)
        BleFrames.checkResult(success.code)
    }

    companion object {
        private const val FINGERPRINT = "sNyzj7iEu5z5i/3B8cCOtJX3l/iB4ZOvz6/Pr8+vz6/Pr8+vz6/Pr8+vz6/Pr8+vz6/Pr8+vz6/Pr8+vz6/Pr4jjh/CcpoPnlqiQ7drp3u+Ku426geXVt9S2gbPU4diy1baCuIAbKkooFnRKKxx/S35PaAJxHCYQKU08VyUZSHVGcxEoQnFGICdADG1fPQ9sDmgDNFYxATEENgw5D20JblhuW28Pbw8rGFQQOFFmUmNSZQE5CjwNPg5oU2pbag9rWj0ONQxvD28Pal44A2FTZQVhWHJDAU0tSHBfbl9qDW1dawk+DmxfZlc0AmNXbggxBWUCNldnUHtPe0tzQXBdeUoKXm9calloVGVRNFZiVGMBZgc3DzkMPVprUzQEMwdjUmICMlRmBmFUNlBpDXgDPw85CDcGNQQzAjEAz/7bv8qzj6OWrZy92rbbrt7gvd6/3Lnau9i11rfUsdKz0K3Or8ypyqvIpcanxKHCo8Ddvt+82brbuJH5iPTO64bqiuiL2azEsdG30++K7YjjhuGE54LlgBt+GXwfeh14E3YRdBdyFXALbglsD2oNaANmAWQHYgVgO145XD9aPVgzVjFUN1I1UCtOKUwvSi1II0YhRCdCJUBbPlk8XzpdOFN0HX0fcFIcdAlhDGcHIHERfkBxFWAsSCZVMRZ7GX1BNEE1UXYbdhIsUTgaWhcwQTBJdSNLJBA9GmoIb1NlVmVCMlA4CjgENQInVTwGMgc+G2kfIxMhFiMEdBZ3EXxGJkYmRiZGJkYmRiZGJkYmRiZGJkYmRiZGJkYmRiZGJkYmRiZGJkYmRmMBc08qSHMUcF1lVzMBM1RmUzdVMBsqHSRCcxF2R3FJKUp4FiwaKxN2TXgW"
    }
}
