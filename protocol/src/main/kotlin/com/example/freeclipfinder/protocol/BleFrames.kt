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
  const val DEVICE_STATUS = 0x16
  const val DEVICE_STATUS_FLAGS = 0x01
  const val START_SOUND = 0x13
  const val STOP_SOUND = 0x14
  const val SOUND_FINISHED = 0x15
  const val CONNECT_AUTH = 0x68
  const val DEVICE_ADV_FREQUENCY = 0x1C
  const val START_NEAR_LINK_FIND = 0x69
  const val STOP_NEAR_LINK_FIND = 0x6A
  const val CMD_CALIBRATE_KEY = 103
  const val CMD_ROTATE = 25
  const val CMD_COMMON_REPLY = 29
  const val REQUEST_TLV = 0x2D
  val deviceStatusTlvs get() = listOf(0x25, 0x41, 0x42)
  val detailTlvs get() = (0x00..0x0D).toList()
}

object BleFrames {
  const val HEADER_SIZE = 6

  fun encode(frame: BleFrame): ByteArray {
    val size = frame.payload.size
    require(frame.sequence in 0..199 && frame.command in 0..255 && frame.flags in 0..255 && size <= 0xFFFFFF)
    return byteArrayOf(frame.sequence.toByte(), frame.command.toByte(), size.toByte(),
      (size shr 8).toByte(), (size shr 16).toByte(), frame.flags.toByte()) + frame.payload
  }

  fun decode(bytes: ByteArray): BleFrame {
    if (bytes.size < HEADER_SIZE) malformed("BLE.header")
    val length = bytes.u(2) or (bytes.u(3) shl 8) or (bytes.u(4) shl 16)
    if (length != bytes.size - HEADER_SIZE || bytes.u(0) >= 200) malformed("BLE.length")
    return BleFrame(bytes.u(0), bytes.u(1), bytes.u(5), bytes.copyOfRange(HEADER_SIZE, bytes.size))
  }

  fun encodeTlvs(tlvs: List<Tlv>): ByteArray = ByteArrayOutputStream().apply {
    for (tlv in tlvs) {
      val type = tlv.type
      val value = tlv.value
      require(type in 0..255 && value.size <= 0xFFFF)
      write(type)
      write(value.size and 0xFF)
      write(value.size shr 8)
      write(value)
    }
  }.toByteArray()

  fun decodeTlvs(bytes: ByteArray): List<Tlv> = buildList {
    var offset = 0
    while (offset < bytes.size) {
      val end = tlvEnd(bytes, offset)
      add(Tlv(bytes.u(offset), bytes.copyOfRange(offset + 3, end)))
      offset = end
    }
  }

  fun chunks(frame: BleFrame, mtu: Int, encrypted: Boolean = false): List<ByteArray> {
    val max = mtu - 3
    require(max >= HEADER_SIZE)
    val encoded = encode(frame)
    if (encoded.size <= max) return listOf(encoded)
    if (encrypted) throw ProtocolException("BLE_MTU", Problem.OFFLINE)
    return buildList {
      var offset = HEADER_SIZE
      var start = 0
      while (offset < encoded.size) {
        val end = tlvEnd(encoded, offset)
        if (end - offset > max) throw ProtocolException("BLE_MTU", Problem.OFFLINE)
        if (end - start > max) {
          add(encoded.copyOfRange(start, offset))
          start = offset
        }
        offset = end
      }
      add(encoded.copyOfRange(start, encoded.size))
    }
  }

  fun success(payload: ByteArray): ByteArray {
    if (payload.isEmpty()) throw ProtocolException("BLE_EMPTY", Problem.OFFLINE)
    val code = payload.u(0)
    if (code != 0) throw ProtocolException("0x" + code.toString(16).padStart(2, '0'), Problem.PROTOCOL)
    return payload.copyOfRange(1, payload.size)
  }

  private fun tlvEnd(bytes: ByteArray, offset: Int): Int {
    if (bytes.size - offset < 3) malformed("BLE.TLV.header")
    val length = bytes.u(offset + 1) or (bytes.u(offset + 2) shl 8)
    val end = offset + 3 + length
    if (end > bytes.size) malformed("BLE.TLV.length")
    return end
  }

  private fun ByteArray.u(index: Int) = this[index].toInt() and 255
}
