package com.example.freeclipfinder.protocol

import kotlin.math.abs
import okhttp3.HttpUrl.Companion.toHttpUrl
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
    val cloud = "https://cloud.huawei.com/".toHttpUrl()
    val auth = "https://id1.cloud.huawei.com/".toHttpUrl()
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
    assertEquals("x", jar.fields(cloud.resolve("findDevice/locate")!!)["pathValue"])
  }

  @Test fun traceIdUsesModuleEpochSecondsAndEightDigitSuffix() {
    val random = WireRandom()
    repeat(100) { assertTrue(random.trace(1700000000L).matches(Regex("01100_02_1700000000_[0-9]{8}"))) }
    assertTrue(random.reflush().matches(Regex("0\\.[0-9]{17}")))
  }

  @Test fun frameHeadSequenceTlvAndMtuReassembly() {
    val seq = BleSequence(198)
    assertEquals(listOf(198, 199, 0, 1), List(4) { seq.next() })
    val fields = (0..4).map { Tlv(it, ByteArray(12) { offset -> (it + offset).toByte() }) }
    val payload = BleFrames.encodeTlvs(fields)
    val frame = BleFrame(199, 0x16, 1, payload)
    val encoded = BleFrames.encode(frame)
    assertEquals("c7164b000001", encoded.copyOfRange(0, 6).toHex())
    val pieces = BleFrames.chunks(frame, 23)
    assertEquals(listOf(6, 15, 15, 15, 15, 15), pieces.map { it.size })
    val reassembled = pieces.reduce(ByteArray::plus)
    val decoded = BleFrames.decode(reassembled)
    assertArrayEquals(encoded, reassembled)
    assertEquals(199, decoded.sequence)
    assertEquals(0x16, decoded.command)
    assertEquals(1, decoded.flags)
    val tlvs = BleFrames.decodeTlvs(decoded.payload)
    for ((expected, actual) in fields.zip(tlvs)) {
      assertEquals(expected.type, actual.type)
      assertArrayEquals(expected.value, actual.value)
    }
    val large = BleFrames.encode(BleFrame(0, 0x08, 0, ByteArray(0x010203)))
    assertEquals("030201", large.copyOfRange(2, 5).toHex())
    assertThrows(ProtocolException::class.java) { BleFrames.decode(encoded.copyOf(encoded.size - 1)) }
    assertThrows(ProtocolException::class.java) { BleFrames.chunks(frame, 23, encrypted = true) }
    assertThrows(ProtocolException::class.java) { BleFrames.decodeTlvs(byteArrayOf(0, 20, 0)) }
  }

  companion object {
    private const val FINGERPRINT = "sNyzj7iEu5z5i/3B8cCOtJX3l/iB4ZOvz6/Pr8+vz6/Pr8+vz6/Pr8+vz6/Pr8+vz6/Pr8+vz6/Pr8+vz6/Pr4jjh/CcpoPnlqiQ7drp3u+Ku426geXVt9S2gbPU4diy1baCuIAbKkooFnRKKxx/S35PaAJxHCYQKU08VyUZSHVGcxEoQnFGICdADG1fPQ9sDmgDNFYxATEENgw5D20JblhuW28Pbw8rGFQQOFFmUmNSZQE5CjwNPg5oU2pbag9rWj0ONQxvD28Pal44A2FTZQVhWHJDAU0tSHBfbl9qDW1dawk+DmxfZlc0AmNXbggxBWUCNldnUHtPe0tzQXBdeUoKXm9calloVGVRNFZiVGMBZgc3DzkMPVprUzQEMwdjUmICMlRmBmFUNlBpDXgDPw85CDcGNQQzAjEAz/7bv8qzj6OWrZy92rbbrt7gvd6/3Lnau9i11rfUsdKz0K3Or8ypyqvIpcanxKHCo8Ddvt+82brbuJH5iPTO64bqiuiL2azEsdG30++K7YjjhuGE54LlgBt+GXwfeh14E3YRdBdyFXALbglsD2oNaANmAWQHYgVgO145XD9aPVgzVjFUN1I1UCtOKUwvSi1II0YhRCdCJUBbPlk8XzpdOFN0HX0fcFIcdAlhDGcHIHERfkBxFWAsSCZVMRZ7GX1BNEE1UXYbdhIsUTgaWhcwQTBJdSNLJBA9GmoIb1NlVmVCMlA4CjgENQInVTwGMgc+G2kfIxMhFiMEdBZ3EXxGJkYmRiZGJkYmRiZGJkYmRiZGJkYmRiZGJkYmRiZGJkYmRiZGJkYmRmMBc08qSHMUcF1lVzMBM1RmUzdVMBsqHSRCcxF2R3FJKUp4FiwaKxN2TXgW"
  }
}
