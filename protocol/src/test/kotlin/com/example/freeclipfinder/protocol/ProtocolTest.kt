package com.example.freeclipfinder.protocol

import kotlin.math.abs
import io.ktor.http.Url
import org.junit.Assert.*
import org.junit.Test

class ProtocolTest {
  @Test fun partialLocationUpdatePreservesPreviousEarbudBatteries() {
    val previous = LocationResult(components = listOf(
      ComponentInfo("0", Battery(72, false), null),
      ComponentInfo("1", Battery(91, true), null),
      ComponentInfo("2", Battery(87, false), null),
    ))
    val partial = LocationResult(components = listOf(
      ComponentInfo("0", Battery(74, false), null),
      ComponentInfo("1", null, "2"),
    ))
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

  @Test fun cookieAliasesAndScopedUpdates() {
    val cloud = Url("https://cloud.huawei.com/")
    val auth = Url("https://id1.cloud.huawei.com/")
    for (name in listOf("CSRFToken", "hicloud_csrf", "csrf_token")) {
      val records = PortalCookies.pasted("Cookie: JSESSIONID=s; $name=csrf==; USER_ID=user; ignored")
      val cookies = PortalCookies(records)
      assertTrue(PortalCookies.valid(cookies.fields(cloud)))
      assertEquals("csrf==", PortalCookies.csrf(cookies.fields(cloud)))
      assertTrue(cookies.fields(auth).isEmpty())
    }

    var persisted = emptyList<CookieRecord>()
    val jar = PortalCookies(onChange = { persisted = it })
    jar.absorb(cloud, listOf("hwwafsesid=initial; Path=/; Secure", "CSRFToken=first; Path=/", "USER_ID=u; Path=/", "aux=x; Path=/"))
    jar.absorb(cloud, listOf("CSRFToken=replaced; Path=/", "hwwafsesid=; Path=/; Max-Age=0",
      "aux=; Path=/; Expires=Thu, 01 Jan 1970 00:00:00 GMT", "pathValue=x; Path=/findDevice"))
    assertEquals("replaced", PortalCookies(persisted).fields(cloud)["CSRFToken"])
    assertFalse(PortalCookies.valid(jar.fields(cloud)))
    assertFalse(jar.fields(cloud).containsKey("aux"))
    assertFalse(jar.fields(cloud).containsKey("pathValue"))
    assertEquals("x", jar.fields(Url("https://cloud.huawei.com/findDevice/locate"))["pathValue"])
  }

  @Test fun traceIdUsesModuleEpochSecondsAndEightDigitSuffix() {
    val random = WireRandom()
    repeat(100) { assertTrue(random.trace(1700000000L).matches(Regex("01100_02_1700000000_[0-9]{8}"))) }
    assertTrue(random.reflush().matches(Regex("0\\.[0-9]{17}")))
  }

  @Test fun cookieRecordsLoadLegacyHeadersAndSortRequestsByPathLength() {
    val root = Url("https://cloud.huawei.com/")
    val child = Url("https://id1.cloud.huawei.com/findDevice/locate")
    val jar = PortalCookies(listOf(
      CookieRecord("cloud.huawei.com", "CSRFToken=global; domain=cloud.huawei.com; path=/; secure"),
      CookieRecord("cloud.huawei.com", "CSRFToken=narrow; domain=cloud.huawei.com; path=/findDevice; secure"),
      CookieRecord("cloud.huawei.com", "USER_ID=user; path=/; secure; httponly"),
    ))
    assertEquals("CSRFToken=narrow; CSRFToken=global", jar.header(child))
    assertEquals("narrow", PortalCookies.csrf(jar.fields(child)))
    assertEquals("CSRFToken=global; USER_ID=user", jar.header(root))
    assertEquals("global", PortalCookies.csrf(jar.fields(Url("https://cloud.huawei.com/findDevices"))))
    jar.absorb(root, listOf("CSRFToken=invalid; Domain=other.example; Path=/"))
    val reloaded = PortalCookies(jar.records())
    assertEquals(jar.header(root), reloaded.header(root))
    assertEquals(jar.header(child), reloaded.header(child))
  }

  @Test fun frameHeadSequenceTlvAndMtuReassembly() {
    val seq = BleSequence(198)
    assertEquals(listOf(198, 199, 0, 1), List(4) { seq.next() })
    val fields = (0..4).map { Tlv(it, ByteArray(12) { offset -> (it + offset).toByte() }) }
    val payload = BleFrames.encodeTlvs(fields)
    val frame = BleFrame(199, 0x16, 0, payload)
    val encoded = BleFrames.encode(frame)
    assertEquals("c71646000000", encoded.copyOfRange(0, 6).toHex())
    val pieces = BleFrames.chunks(frame, 23)
    assertEquals(listOf(20, 14, 14, 14, 14), pieces.map { it.size })
    val reassembled = pieces.reduce(ByteArray::plus)
    val decoded = BleFrames.decode(reassembled)
    assertArrayEquals(encoded, reassembled)
    assertEquals(199, decoded.sequence)
    assertEquals(0x16, decoded.command)
    assertEquals(0, decoded.flags)
    val tlvs = BleFrames.decodeTlvs(decoded.payload)
    for ((expected, actual) in fields.zip(tlvs)) {
      assertEquals(expected.type, actual.type)
      assertArrayEquals(expected.value, actual.value)
    }
    val large = BleFrames.encode(BleFrame(0, 0x08, 0, ByteArray(0x010203)))
    assertEquals("030201", large.copyOfRange(2, 5).toHex())
    assertThrows(ProtocolException::class.java) { BleFrames.decode(encoded.copyOf(encoded.size - 1)) }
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
    val frame = BleFrame(0, 0x11, 0, encoded)
    val chunks = BleFrames.chunks(frame, 512)
    assertEquals(listOf(410, 132), chunks.map(ByteArray::size))
    assertArrayEquals(BleFrames.encode(frame), chunks.reduce(ByteArray::plus))
    assertThrows(ProtocolException::class.java) { BleFrames.decodeTlvs(byteArrayOf(0x22, 201.toByte()) + ByteArray(201)) }
  }

  @Test fun encryptedFragmentsHaveIndexAndRoundTripAsOneGcmStream() {
    val key = ByteArray(16) { it.toByte() }
    val crypto = PairingCrypto()
    val plaintext = BleFrames.encodeTlvs(listOf(Tlv(0x27, ByteArray(460) { it.toByte() })))
    val sequence = BleSequence(199)
    val logical = BleFrames.seal(sequence.next(), 0x19, plaintext, crypto, key)
    val chunks = BleFrames.chunks(logical, 512, sequence::next)
    assertEquals(listOf(211, 211, 103), chunks.map(ByteArray::size))
    assertEquals("c719cd000001020001", chunks[0].copyOfRange(0, 9).toHex())
    assertEquals("0019cd000001020101", chunks[1].copyOfRange(0, 9).toHex())
    assertEquals("011961000001020201", chunks[2].copyOfRange(0, 9).toHex())

    val assembler = BleFrameAssembler()
    assertNull(assembler.accept(chunks[0]))
    assertNull(assembler.accept(chunks[2]))
    val reassembled = checkNotNull(assembler.accept(chunks[1]))
    assertEquals(199, reassembled.sequence)
    assertEquals(BleFrames.ENCRYPTED, reassembled.flags)
    assertArrayEquals(logical.payload, reassembled.payload)
    assertArrayEquals(plaintext, BleFrames.open(reassembled, crypto, key))
    assertThrows(ProtocolException::class.java) { BleFrames.open(reassembled, crypto, null) }
    val malformed = chunks[0].copyOf().apply { this[7] = 3 }
    assertThrows(ProtocolException::class.java) { BleFrameAssembler().accept(malformed) }

    for (size in 200..203) {
      val clear = ByteArray(size - 32)
      val one = BleFrames.seal(0, 0x19, clear, crypto, key)
      val encoded = BleFrames.chunks(one, 512)
      assertEquals(if (size > 202) 2 else 1, encoded.size)
      assertEquals(if (size == 200) 206 else minOf(202, size) + 9, encoded.first().size)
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
