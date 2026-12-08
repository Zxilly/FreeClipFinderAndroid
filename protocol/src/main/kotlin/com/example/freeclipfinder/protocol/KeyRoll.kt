package com.example.freeclipfinder.protocol

import kotlin.math.abs

class PreviousRoll(val shortToken: ByteArray, val longKey: ByteArray, val longToken: ByteArray)

object KeyRoll {
  fun payload(
    now: Long,
    pairingTime: Long,
    offsetMinutes: Int,
    broadcastPublicKey: ByteArray,
    previous: PreviousRoll? = null,
  ): ByteArray {
    val period = PairingCrypto.period(now, pairingTime)
    if (period > 1 && previous == null) throw ProtocolException("KEY_ROLL_MATERIAL_REQUIRED", Problem.FORMAT)
    require(broadcastPublicKey.isNotEmpty() && (period != 1 || previous == null))
    val untilNext = (pairingTime + period * PairingCrypto.PERIOD_MS - now).coerceAtLeast(20_000)
    val data = le32(untilNext.toInt()) + le32(period) + broadcastPublicKey
    val roll = if (previous == null) data else {
      require(previous.shortToken.size == 32 && previous.longKey.size == 16 && previous.longToken.isNotEmpty())
      data + previous.shortToken + previous.longKey + previous.longToken
    }
    return BleFrames.encodeTlvs(listOf(
      Tlv(BleCommands.KEY_ROLL_DATA_TLV, roll),
      Tlv(BleCommands.UTC_TLV, le64(now)),
      Tlv(BleCommands.TIME_ZONE_TLV, byteArrayOf((offsetMinutes / 60).toByte(), abs(offsetMinutes % 60).toByte())),
    ))
  }
}
