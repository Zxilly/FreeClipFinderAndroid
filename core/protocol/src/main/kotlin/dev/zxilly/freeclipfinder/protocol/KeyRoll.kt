package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import kotlin.math.abs
import kotlinx.io.readByteArray
import kotlinx.io.readIntLe
import kotlinx.io.readLongLe
import kotlinx.io.writeIntLe

class PreviousRoll(val shortToken: ByteArray, val longKey: ByteArray, val longToken: ByteArray)

/** Expiry delay (LE32), period (LE32), broadcast key, then optional short token (32 B), LTK (16 B) and long token. */
internal class KeyRollData(val untilNext: Int, val period: Int, val broadcastPublicKey: ByteArray, val previous: PreviousRoll?) {
    fun serialize() = wireBytes {
        writeIntLe(untilNext)
        writeIntLe(period)
        write(broadcastPublicKey)
        if (previous != null) {
            write(previous.shortToken)
            write(previous.longKey)
            write(previous.longToken)
        }
    }

    companion object {
        fun parse(bytes: ByteArray, publicKeySize: Int): KeyRollData {
            require(publicKeySize > 0 && bytes.size >= 8 + publicKeySize)
            val source = bytes.wireSource()
            val untilNext = source.readIntLe()
            val period = source.readIntLe()
            val key = source.readByteArray(publicKeySize)
            require(if (period == 1) source.exhausted() else period > 1 && source.size > 48)
            val history = if (period == 1) {
                null
            } else {
                PreviousRoll(source.readByteArray(32), source.readByteArray(16), source.readByteArray())
            }
            return KeyRollData(untilNext, period, key, history)
        }
    }
}

/** UTC time (LE64) and time zone (signed hour, unsigned minute) in separate TLVs. */
internal class KeyRollClock(val utc: Long, val hours: Int, val minutes: Int) {
    fun serializeUtc() = le64(utc)
    fun serializeTimeZone() = wireBytes {
        writeOctet(hours)
        writeOctet(minutes)
    }

    companion object {
        fun parse(utc: ByteArray, timezone: ByteArray): KeyRollClock {
            require(utc.size == Long.SIZE_BYTES && timezone.size == 2)
            val zone = timezone.wireSource()
            return KeyRollClock(utc.wireSource().readLongLe(), zone.readByte().toInt(), zone.readOctet())
        }
    }
}

object KeyRoll {
    fun payload(
        now: Long,
        pairingTime: Long,
        offsetMinutes: Int,
        broadcastPublicKey: ByteArray,
        previous: PreviousRoll? = null
    ): ByteArray {
        val period = PairingCrypto.period(now, pairingTime)
        if (period > 1 && previous == null) throw ProtocolException("KEY_ROLL_MATERIAL_REQUIRED", Problem.FORMAT)
        require(broadcastPublicKey.isNotEmpty() && (period != 1 || previous == null))
        val untilNext = (pairingTime + period * PairingCrypto.PERIOD_MS - now).coerceAtLeast(20_000)
        require(previous == null || (previous.shortToken.size == 32 && previous.longKey.size == 16 && previous.longToken.isNotEmpty()))
        val roll = KeyRollData(untilNext.toInt(), period, broadcastPublicKey, previous)
        val clock = KeyRollClock(now, offsetMinutes / 60, abs(offsetMinutes % 60))
        return BleFrames.encodeTlvs(
            listOf(
                Tlv(BleCommands.KEY_ROLL_DATA_TLV, roll.serialize()),
                Tlv(BleCommands.UTC_TLV, clock.serializeUtc()),
                Tlv(BleCommands.TIME_ZONE_TLV, clock.serializeTimeZone())
            )
        )
    }
}
