package dev.zxilly.freeclipfinder.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PairingMessagesTest {
    @Test fun fieldCodecsRoundTripIndependentPacketFixtures() {
        val nonce = ByteArray(32) { it.toByte() }
        val y = ByteArray(32) { (it + 32).toByte() }
        val tag = ByteArray(16) { (it + 64).toByte() }
        val c0 = ByteArray(262) { (it + 80).toByte() }
        val gcm = nonce.copyOf(16) + c0 + tag
        assertArrayEquals(gcm, GcmEnvelope.parse(gcm).serialize())
        val ecies = nonce + y + c0 + tag
        assertArrayEquals(ecies, EciesEnvelope.parse(ecies).serialize())
        val c1 = nonce + y + c0
        assertArrayEquals(c1, C1Body.parse(c1).serialize())

        val fids = PairingFixture.fids
        val v = PairingFixture.signedC2(y, fids)
        val signature = PairingFixture.sign(v)
        val body = v + signature
        assertArrayEquals(body, C2Body.parse(body).serialize())
        assertArrayEquals(v, C2Signed.parse(v, fids.size).serialize())
        val c2 = y + nonce.copyOf(16) + body + tag
        assertArrayEquals(c2, C2Envelope.parse(c2).serialize())

        val origin = "0807060504030201".fromHex() + v + signature + PairingFixture.p224(5).publicKey
        assertArrayEquals(origin, C3Body.parse(origin).serialize())
        val c3 = nonce.copyOf(16) + origin + tag + y
        assertArrayEquals(c3, C3Envelope.parse(c3).serialize())

        val clear = PairingFixture.c4Plain(fids, listOf(PairingFixture.p224(5), PairingFixture.p224(6)))
        assertArrayEquals(clear, C4Body.parse(clear, fids.size).serialize())
        val c4c5 = nonce.copyOf(16) + clear + tag + PairingFixture.c5
        assertArrayEquals(c4c5, C4C5Envelope.parse(c4c5, fids.size).serialize())
    }

    @Test fun keyRollCodecReadsTheWireTimeAndHistoricalFields() {
        val key = PairingCrypto.publicKeyPrefix(PairingFixture.p224(5).publicKey)
        val short = ByteArray(32) { 7 }
        val longKey = ByteArray(16) { 9 }
        val long = ByteArray(32) { 11 }
        val roll = "204e000060000000".fromHex() + key + short + longKey + long
        val data = KeyRollData.parse(roll, 6)
        assertEquals(20_000, data.untilNext)
        assertEquals(96, data.period)
        assertArrayEquals(long, data.previous?.longToken)
        assertArrayEquals(roll, data.serialize())

        val time = KeyRollClock.parse("0807060504030201".fromHex(), "831e".fromHex())
        assertEquals(0x0102030405060708L, time.utc)
        assertEquals(-3, time.hours)
        assertEquals(30, time.minutes)
        assertEquals("0807060504030201", time.serializeUtc().toHex())
        assertEquals("831e", time.serializeTimeZone().toHex())
    }
}
