package com.example.freeclipfinder.protocol

import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

class BleFrame(val sequence: Int, val command: Int, val flags: Int, val payload: ByteArray)
class Tlv(val type: Int, val value: ByteArray)

class BleSequence(initial: Int = 0) {
  private val sequence = AtomicInteger(initial.also { require(it in 0..199) })
  fun next(): Int = sequence.getAndUpdate { (it + 1) % 200 }
}

object BleCommands {
  const val SERVICE_ID = 0x33
  const val SERVICE = "c574edb3-6551-473b-bad8-65035f07e4a8"
  const val WRITE = "0f9f8001-2ab2-45fb-82db-ba8efceae4b6"
  const val NOTIFY = "0f9f8002-2ab2-45fb-82db-ba8efceae4b6"
  const val CCCD = "00002902-0000-1000-8000-00805f9b34fb"
  const val DEVICE_DETAIL = 0x08
  const val START_CONFIGURATION = 0x10
  const val CONFIGURATION_FINAL = 0x11
  const val FINISH_CONFIGURATION = 0x12
  const val START_SOUND = 0x13
  const val STOP_SOUND = 0x14
  const val SOUND_FINISHED = 0x15
  const val DEVICE_STATUS = 0x16
  const val UNPAIR = 0x18
  const val KEY_ROLL = 0x19
  const val DEVICE_ADV_FREQUENCY = 0x1C
  const val RECEIVE_RESULT = 0x1D

  const val FIND_NETWORK_VERSION_TLV = 0x08
  const val CONFIGURATION_NONCE_TLV = 0x20
  const val CONFIGURATION_FINAL_TLV = 0x22
  const val CONFIGURATION_FINISH_TLV = 0x24
  const val KEY_ROLL_DATA_TLV = 0x27
  const val UTC_TLV = 0x2B
  const val ADV_FREQUENCY_TLV = 0x2C
  const val TIME_ZONE_TLV = 0x43
  const val REQUEST_TLV = 0x81
}

object BleFrames {
  const val HEADER_SIZE = 6
  const val PLAIN = 0x00
  const val ENCRYPTED = 0x01
  const val TLV_MAX = 200
  const val ENCRYPTED_CHUNK = 202
  internal const val FRAGMENT_HEADER = 3

  fun encode(frame: BleFrame): ByteArray {
    val size = frame.payload.size
    require(frame.sequence in 0..199 && frame.command in 0..255 &&
      frame.flags in PLAIN..ENCRYPTED && size <= 0xFFFFFF)
    return byteArrayOf(frame.sequence.toByte(), frame.command.toByte(), size.toByte(),
      (size shr 8).toByte(), (size shr 16).toByte(), frame.flags.toByte()) + frame.payload
  }

  fun decode(bytes: ByteArray): BleFrame {
    if (bytes.size < HEADER_SIZE) malformed("BLE.header")
    val length = bytes.wireByte(2) or (bytes.wireByte(3) shl 8) or (bytes.wireByte(4) shl 16)
    if (length != bytes.size - HEADER_SIZE || bytes.wireByte(0) >= 200) malformed("BLE.length")
    val flags = bytes.wireByte(5)
    if (flags !in PLAIN..ENCRYPTED) malformed("BLE.flags")
    return BleFrame(bytes.wireByte(0), bytes.wireByte(1), flags, bytes.copyOfRange(HEADER_SIZE, bytes.size))
  }

  fun encodeTlvs(tlvs: List<Tlv>): ByteArray = ByteArrayOutputStream().apply {
    for (tlv in tlvs) {
      require(tlv.type in 0..255)
      var offset = 0
      do {
        val count = minOf(TLV_MAX, tlv.value.size - offset)
        write(tlv.type)
        write(count)
        write(tlv.value, offset, count)
        offset += count
      } while (offset < tlv.value.size)
    }
  }.toByteArray()

  fun decodeTlvs(bytes: ByteArray): List<Tlv> = buildList {
    var offset = 0
    var type = -1
    val value = ByteArrayOutputStream()
    while (offset < bytes.size) {
      val end = tlvEnd(bytes, offset)
      val nextType = bytes.wireByte(offset)
      if (type != nextType) {
        if (type >= 0) add(Tlv(type, value.toByteArray()))
        value.reset()
        type = nextType
      }
      value.write(bytes, offset + 2, end - offset - 2)
      offset = end
    }
    if (type >= 0) add(Tlv(type, value.toByteArray()))
  }

  fun seal(sequence: Int, command: Int, plaintext: ByteArray, crypto: PairingCrypto, key: ByteArray?): BleFrame =
    if (key == null) BleFrame(sequence, command, PLAIN, plaintext)
    else BleFrame(sequence, command, ENCRYPTED, crypto.gcm(key, plaintext, null))

  fun open(frame: BleFrame, crypto: PairingCrypto, key: ByteArray?): ByteArray {
    val expected = if (key == null) PLAIN else ENCRYPTED
    if (frame.flags != expected) malformed("BLE.flags")
    if (key == null) return frame.payload
    if (frame.payload.size < PairingCrypto.IV_LEN + PairingCrypto.TAG_LEN) malformed("BLE.ciphertext")
    return crypto.openGcm(key, frame.payload, null)
  }

  fun chunks(frame: BleFrame, mtu: Int, nextSequence: () -> Int = { frame.sequence }): List<ByteArray> {
    val maximum = minOf(mtu - 3, 512)
    if (maximum < HEADER_SIZE) mtuError()
    if (frame.flags == ENCRYPTED && frame.payload.size > TLV_MAX) {
      val count = (frame.payload.size + ENCRYPTED_CHUNK - 1) / ENCRYPTED_CHUNK
      if (count > 256) malformed("BLE.fragmentCount")
      return List(count) { index ->
        val offset = index * ENCRYPTED_CHUNK
        val piece = frame.payload.copyOfRange(offset, minOf(frame.payload.size, offset + ENCRYPTED_CHUNK))
        val prefix = byteArrayOf((count - 1).toByte(), index.toByte(), frame.flags.toByte())
        encode(BleFrame(if (index == 0) frame.sequence else nextSequence(), frame.command, frame.flags, prefix + piece))
          .also { if (it.size > maximum) mtuError() }
      }
    }
    val encoded = encode(frame)
    if (encoded.size <= maximum) return listOf(encoded)
    if (frame.flags != PLAIN) mtuError()
    return buildList {
      var start = 0
      var offset = 0
      while (offset < frame.payload.size) {
        val end = tlvEnd(frame.payload, offset)
        val absoluteStart = HEADER_SIZE + offset
        if (end - offset > maximum) mtuError()
        if (HEADER_SIZE + end - start > maximum) {
          add(encoded.copyOfRange(start, absoluteStart))
          start = absoluteStart
        }
        offset = end
      }
      add(encoded.copyOfRange(start, encoded.size))
    }
  }

  fun result(payload: ByteArray): BleResult {
    val value = if (payload.size == 2) payload else decodeTlvs(payload).singleOrNull()?.value
    if (value == null || value.size != 2) malformed("BLE.receiveResult")
    return BleResult(value.wireByte(0), value.wireByte(1))
  }

  fun checkResult(code: Int) {
    if (code != 0) throw ProtocolException("0x" + code.toString(16).padStart(2, '0'), Problem.PROTOCOL)
  }

  private fun tlvEnd(bytes: ByteArray, offset: Int): Int {
    if (bytes.size - offset < 2) malformed("BLE.TLV.header")
    val count = bytes.wireByte(offset + 1)
    val end = offset + 2 + count
    if (count > TLV_MAX || end > bytes.size) malformed("BLE.TLV.length")
    return end
  }

  private fun mtuError(): Nothing = throw ProtocolException("BLE_MTU", Problem.OFFLINE)
}

class BleResult(val source: Int, val code: Int)

/** Fragments from a GATT connection are ordered and belong to a single active exchange. */
class BleFrameAssembler {
  private var assembly: Assembly? = null

  fun accept(bytes: ByteArray): BleFrame? {
    val frame = BleFrames.decode(bytes)
    if (frame.flags == BleFrames.PLAIN) return frame
    val current = assembly
    if (current == null && frame.payload.size <= BleFrames.TLV_MAX) return frame
    if (current != null && current.command != frame.command && frame.payload.size <= BleFrames.TLV_MAX) return frame
    val payload = frame.payload
    if (payload.size <= BleFrames.FRAGMENT_HEADER) malformed("BLE.fragment")
    val count = payload.wireByte(0) + 1
    val index = payload.wireByte(1)
    val size = payload.size - BleFrames.FRAGMENT_HEADER
    if (index >= count || payload.wireByte(2) != frame.flags || size > BleFrames.ENCRYPTED_CHUNK ||
      (index < count - 1 && size != BleFrames.ENCRYPTED_CHUNK) ||
      (count == 1 && size <= BleFrames.TLV_MAX)) malformed("BLE.fragment")
    val pending = current ?: Assembly(frame.command, frame.flags, count, frame.sequence).also { assembly = it }
    if (pending.command != frame.command || pending.flags != frame.flags || pending.pieces.size != count) malformed("BLE.fragmentSeries")
    val piece = payload.copyOfRange(BleFrames.FRAGMENT_HEADER, payload.size)
    val old = pending.pieces[index]
    if (old != null && !old.contentEquals(piece)) malformed("BLE.fragmentDuplicate")
    pending.pieces[index] = piece
    if (index == 0) pending.sequence = frame.sequence
    if (pending.pieces.any { it == null }) return null
    val joined = ByteArrayOutputStream().apply { pending.pieces.forEach { write(checkNotNull(it)) } }.toByteArray()
    assembly = null
    return BleFrame(pending.sequence, frame.command, frame.flags, joined)
  }

  private class Assembly(val command: Int, val flags: Int, count: Int, var sequence: Int) {
    val pieces = arrayOfNulls<ByteArray>(count)
  }
}

internal fun ByteArray.wireByte(index: Int): Int = this[index].toInt() and 255
