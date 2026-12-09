package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.WireReply
import io.ktor.http.Headers
import io.ktor.http.Url
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bouncycastle.asn1.sec.SECNamedCurves
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingHandshakeTest {
    @Test fun pairingOrdersGattCloudKeyRollAndLocalCommit() = runTest {
        val fixture = Fixture()
        val records = fixture.bind()
        assertEquals(
            listOf(
                "detail", "keys", "save-public", "C0", "prepare", "previous", "C3", "complete",
                "finish", "end:0", "roll", "save-local"
            ),
            fixture.calls
        )
        val bound = records.single()
        assertSame(bound, fixture.saved.single())
        assertEquals(Fixture.NOW - 20_000, bound.pairingTime)
        assertEquals(Fixture.NOW + 100, bound.bindTime)
        assertEquals("FreeClip test", bound.displayName)
        assertEquals("product-fixture", bound.productId)
        assertEquals(PairingFixture.fids.first(), bound.fid)
        assertArrayEquals(PairingFixture.uid, bound.uid)
        assertArrayEquals(PairingFixture.r, bound.random)
        assertArrayEquals(fixture.nonce, bound.nonce)
        assertArrayEquals(fixture.master, bound.mkTO)
        assertEquals(listOf(PairingStage.C0, PairingStage.REGISTER, PairingStage.KEY_ROLL), fixture.stages)
    }

    @Test fun validationFailureAndCancellationCloseCloudSessionWithDistinctEvents() = runTest {
        val bad = Fixture(failAtFinal = ProtocolException("C4_STATUS", Problem.PROTOCOL))
        val failed = runCatching { bad.bind() }.exceptionOrNull() as ProtocolException
        assertEquals("C4_STATUS", failed.code)
        assertEquals("end:2", bad.calls.last())
        assertFalse(bad.calls.contains("complete"))
        assertTrue(bad.saved.isEmpty())

        val cancelled = Fixture(failAtFinal = CancellationException("fixture"))
        val error = runCatching { cancelled.bind() }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals("end:1", cancelled.calls.last())
        assertTrue(cancelled.saved.isEmpty())
    }

    @Test fun gattFailureAfterCloudCommitPreservesKeys() = runTest {
        val fixture = Fixture(failAtRoll = true)
        val error = runCatching { fixture.bind() }.exceptionOrNull() as ProtocolException
        assertEquals("GATT_WRITE", error.code)
        assertEquals(listOf("end:0", "roll", "save-local"), fixture.calls.takeLast(3))
        assertEquals(1, fixture.saved.size)
    }

    @Test fun multiFidSemicolonPreparationBindsAllComponents() = runTest {
        val fixture = Fixture(fids = PairingFixture.fids)
        val records = fixture.bind()
        assertEquals(2, records.size)
        assertEquals(PairingFixture.fids, records.map(PairingRecord::fid))
        assertTrue(records.all { it.serial == PairingFixture.fids.first() })
    }

    @Test fun keyRollTlvLayoutIncludesExpiryPeriodTimeAndTimeZone() {
        val prefix = PairingCrypto.publicKeyPrefix(PairingFixture.p224(17).publicKey)
        val previousShort = PreviousRoll(ByteArray(32) { 7 }, ByteArray(16) { 9 }, ByteArray(0))
        val previousLong = PreviousRoll(ByteArray(32) { 7 }, ByteArray(16) { 9 }, ByteArray(32) { 11 })
        val time = 0x0001020304050607L
        val first = BleFrames.decodeTlvs(KeyRoll.payload(time, time - 890_000, 480, prefix))
        assertEquals(listOf(0x27, 0x2B, 0x43), first.map(Tlv::type))
        assertEquals("204e000001000000", first[0].value.copyOfRange(0, 8).toHex())
        assertArrayEquals(prefix, first[0].value.copyOfRange(8, first[0].value.size))
        assertEquals("0706050403020100", first[1].value.toHex())
        assertEquals("0800", first[2].value.toHex())
        val next = BleFrames.decodeTlvs(KeyRoll.payload(time, time - 1_000_000, -210, prefix, previousShort))
        assertEquals("00350c0002000000", next[0].value.copyOfRange(0, 8).toHex())
        assertArrayEquals(
            prefix + previousShort.shortToken + previousShort.longKey,
            next[0].value.copyOfRange(8, next[0].value.size)
        )
        assertEquals("831e", next[2].value.toHex())
        val dayRoll = BleFrames.decodeTlvs(KeyRoll.payload(time, time - 95 * PairingCrypto.PERIOD_MS - 10_000, 480, prefix, previousLong))
        assertArrayEquals(
            prefix + previousLong.shortToken + previousLong.longKey + previousLong.longToken,
            dayRoll[0].value.copyOfRange(8, dayRoll[0].value.size)
        )
        assertEquals(
            "KEY_ROLL_MATERIAL_REQUIRED",
            assertThrows(ProtocolException::class.java) {
                KeyRoll.payload(time, time - 900_000, 480, prefix)
            }.code
        )
    }

    private class Fixture(
        private val failAtFinal: Exception? = null,
        private val failAtRoll: Boolean = false,
        private val fids: List<String> = listOf(PairingFixture.fids.first())
    ) : PairingLink,
        WireTransport {
        private val crypto = PairingCrypto()
        private val server = crypto.x25519(ByteArray(32) { (it + 11).toByte() })
        private val tag = crypto.x25519(ByteArray(32) { (it + 64).toByte() })
        private val z = crypto.x25519(ByteArray(32) { (it + 128).toByte() })
        private val fid = fids.first()
        private val c0 = ByteArray(262) { it.toByte() }
        private val v = PairingFixture.signedC2(tag.publicKey, fids)
        private val signature = PairingFixture.sign(v)
        private lateinit var session: String
        private lateinit var y: ByteArray
        private lateinit var phonePoint: ByteArray
        lateinit var nonce: ByteArray
            private set
        lateinit var master: ByteArray
            private set
        var saved = emptyList<PairingRecord>()
        val calls = mutableListOf<String>()
        val stages = mutableListOf<PairingStage>()

        suspend fun bind(): List<PairingRecord> {
            val cloud = FindNetworkApi(this, { NetworkIdentity("mock", "mock-id", "test-model", "test-token") })
            return PairingHandshake(cloud, crypto, clock = { NOW }, timezone = { 480 }).bind(
                this,
                "scan name",
                saveServerKey = { requested, reply ->
                    calls += "save-public"
                    assertEquals("2", requested)
                    assertEquals("10", reply.version)
                },
                previousPairingTime = { uid, serial ->
                    calls += "previous"
                    assertArrayEquals(PairingFixture.uid, uid)
                    assertEquals(fid, serial)
                    NOW - 920_000
                },
                save = {
                    calls += "save-local"
                    saved = it
                },
                stage = { stages += it }
            )
        }

        override suspend fun exchange(command: Int, payload: ByteArray, key: ByteArray?): ByteArray {
            assertNull(key)
            return when (command) {
                0x08 -> {
                    calls += "detail"
                    assertEquals(0, payload.size)
                    BleFrames.encodeTlvs(
                        listOf(
                            Tlv(0x08, byteArrayOf(1, 0, 0, 5)),
                            Tlv(0x09, "2".encodeToByteArray())
                        )
                    )
                }

                0x10 -> {
                    calls += "C0"
                    nonce = value(payload, 0x20)
                    assertEquals(32, nonce.size)
                    field(0x20, c0)
                }

                0x11 -> {
                    calls += "C3"
                    failAtFinal?.let { throw it }
                    val bytes = value(payload, 0x22)
                    val expectedLen = PairingCrypto.C3_Y_LEN + (fids.size - 1) * C2Body.BYTES_PER_FID
                    assertEquals(expectedLen, bytes.size)
                    assertArrayEquals(y, bytes.copyOfRange(expectedLen - 32, expectedLen))
                    val wkTO = crypto.hkdf(tag.agree(y), null, "workkey2".encodeToByteArray(), 16)
                    val decrypted = crypto.openGcm(wkTO, bytes.copyOf(expectedLen - 32), y)
                    assertArrayEquals(le64(NOW) + v + signature, decrypted.copyOf(decrypted.size - 57))
                    phonePoint = decrypted.takeLast(57).toByteArray()
                    val shares = List(fids.size) { PairingFixture.p224(5 + it) }
                    val clear = PairingFixture.c4Plain(fids, shares)
                    field(0x22, PairingFixture.c4c5(crypto, master, fid, nonce, clear))
                }

                else -> error("Unexpected command $command")
            }
        }

        override suspend fun write(command: Int, payload: ByteArray) {
            calls += "finish"
            assertEquals(0x12, command)
            assertArrayEquals(byteArrayOf(0x24, 0x01, 0x00), payload)
        }

        override suspend fun send(command: Int, payload: ByteArray, key: ByteArray) {
            calls += "roll"
            assertEquals(0x19, command)
            assertEquals(16, key.size)
            assertArrayEquals(crypto.longKey(master, fid, nonce, PairingFixture.r, 1), key)
            val values = BleFrames.decodeTlvs(payload)
            assertEquals(listOf(0x27, 0x2B, 0x43), values.map(Tlv::type))
            assertEquals("806d0d0001000000", values[0].value.copyOfRange(0, 8).toHex())
            assertEquals(14, values[0].value.size)
            val curve = SECNamedCurves.getByName("secp224r1")
            val combined = curve.curve.decodePoint(phonePoint).add(curve.g.multiply(BigInteger.valueOf(5))).getEncoded(false)
            val expectedRoll = crypto.shortPeriodRoll(combined, master, fid, nonce, PairingFixture.r, 1)
            assertArrayEquals(expectedRoll.publicKeyPrefix, values[0].value.copyOfRange(8, 14))
            assertArrayEquals(le64(NOW), values[1].value)
            assertArrayEquals(byteArrayOf(8, 0), values[2].value)
            if (failAtRoll) throw ProtocolException("GATT_WRITE", Problem.OFFLINE)
        }

        override suspend fun postJson(url: Url, headers: Headers, body: JsonObject): WireReply<Url> {
            val data = when (url.toString().removePrefix(FindNetworkApi.BASE)) {
                "tag/findnetworkpubkey/list" -> {
                    calls += "keys"
                    assertEquals("2", body.text("version"))
                    buildJsonObject {
                        put(
                            "pubKeys",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("version", "10")
                                        put("qE", server.publicKey.toHex())
                                        put("qA", PairingFixture.signPublic.toHex())
                                    }
                                )
                            )
                        )
                    }
                }

                "tag/pairing/preparation" -> {
                    calls += "prepare"
                    session = body.required("sessionId")
                    assertTrue(session.matches(Regex("(3[0-9]){64}")))
                    assertEquals("10", body.text("pubVersion"))
                    val c1 = crypto.eciesDecrypt(server, body.required("pairingMsg").fromHex())
                    y = c1.copyOfRange(32, 64)
                    assertArrayEquals(nonce + y + c0, c1)
                    master = crypto.hkdf(tag.agree(y), null, v + fid.encodeToByteArray(), 16)
                    buildJsonObject {
                        put("pairingMsg", PairingFixture.c2(crypto, z, y, v, signature).toHex())
                        put("pairingTime", NOW)
                        put("prodId", "product-fixture")
                        put("fid", fids.joinToString(";"))
                        put("displayName", "FreeClip test")
                    }
                }

                "tag/pairing/completion" -> {
                    calls += "complete"
                    assertEquals(session, body.text("sessionId"))
                    assertEquals(PairingFixture.c5.toUpperHex(), body.text("pairingMsg"))
                    buildJsonObject {}
                }

                "tag/pairing/end" -> {
                    calls += "end:" + body.text("event")
                    assertEquals(session, body.text("sessionId"))
                    assertEquals(NOW.toString(), body.text("bindTime"))
                    buildJsonObject { put("bindTime", NOW + 100) }
                }

                else -> error("Unexpected route $url")
            }
            return WireReply(
                url,
                200,
                buildJsonObject {
                    put("retCode", "0")
                    put("data", data)
                }.toString()
            )
        }

        override suspend fun get(url: Url, headers: Headers): WireReply<Url> = error("Unexpected GET")
        override suspend fun postForm(url: Url, headers: Headers, body: Map<String, String>): WireReply<Url> = error("Unexpected form")

        private fun field(type: Int, value: ByteArray) = BleFrames.encodeTlvs(listOf(Tlv(type, value)))

        private fun value(payload: ByteArray, type: Int): ByteArray {
            val field = BleFrames.decodeTlvs(payload).single()
            assertEquals(type, field.type)
            return field.value
        }

        companion object {
            const val NOW = 1_700_000_000_000L
        }
    }
}
