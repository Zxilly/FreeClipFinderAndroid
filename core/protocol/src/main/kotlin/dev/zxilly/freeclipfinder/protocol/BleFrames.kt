package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import kotlinx.io.Buffer
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.readByteArray

class BleFrame(val command: Int, val flags: Int, val payload: ByteArray)

class Tlv(val type: Int, val value: ByteArray)

object BleCommands {
    const val SERVICE_ID = 0x33
    const val CONFIG_TYPE = 0x01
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

    const val FIRMWARE_VERSION_TLV = 0x08
    const val FIND_NETWORK_VERSION_TLV = 0x09
    const val CONFIGURATION_NONCE_TLV = 0x20
    const val CONFIGURATION_FINAL_TLV = 0x22
    const val CONFIGURATION_FINISH_TLV = 0x24
    const val KEY_ROLL_DATA_TLV = 0x27
    const val UTC_TLV = 0x2B
    const val ADV_FREQUENCY_TLV = 0x2C
    const val TIME_ZONE_TLV = 0x43
    const val REQUEST_TLV = 0x81

    /** Queries 0x00–0x08 and unsolicited results have no configType, so the request is serviceId‖cmdId. */
    fun shortHeader(command: Int) = command <= DEVICE_DETAIL || command == SOUND_FINISHED
}

object BleFrames {
    const val HEADER_SIZE = 6
    const val PLAIN = 0x00
    const val ENCRYPTED = 0x01
    const val TLV_MAX = 200
    const val ENCRYPTED_CHUNK = 202

    fun encode(frame: BleFrame): ByteArray {
        if (frame.payload.size > TLV_MAX) malformed("BLE.package")
        return single(frame)
    }

    fun decode(bytes: ByteArray): BleFrame {
        val packet = parse(bytes)
        if (packet.packages != 0) malformed("BLE.fragment")
        return BleFrame(packet.command, packet.flags, packet.piece)
    }

    fun encodeTlvs(tlvs: List<Tlv>): ByteArray = encodeTlvs(tlvs, TLV_MAX)

    private fun encodeTlvs(tlvs: List<Tlv>, valueLimit: Int): ByteArray = wireBytes {
        for (tlv in tlvs) {
            val source = tlv.value.wireSource()
            do {
                val value = source.readByteArray(minOf(source.size, valueLimit.toLong()).toInt())
                BleTlvChunk(tlv.type, value).serialize(this)
            } while (!source.exhausted())
        }
    }

    fun decodeTlvs(bytes: ByteArray): List<Tlv> = buildList {
        val source = bytes.wireSource()
        var type = -1
        val value = Buffer()
        while (!source.exhausted()) {
            val chunk = BleTlvChunk.parse(source)
            if (type != chunk.type) {
                if (type >= 0) add(Tlv(type, value.readByteArray()))
                type = chunk.type
            }
            value.write(chunk.value)
        }
        if (type >= 0) add(Tlv(type, value.readByteArray()))
    }

    fun seal(command: Int, plaintext: ByteArray, crypto: PairingCrypto, key: ByteArray?): BleFrame = if (key == null) {
        BleFrame(command, PLAIN, plaintext)
    } else {
        BleFrame(command, ENCRYPTED, crypto.gcm(key, plaintext, null))
    }

    fun open(frame: BleFrame, crypto: PairingCrypto, key: ByteArray?): ByteArray {
        val expected = if (key == null) PLAIN else ENCRYPTED
        if (frame.flags != expected) malformed("BLE.flags")
        if (key == null) return frame.payload
        if (frame.payload.size < PairingCrypto.IV_LEN + PairingCrypto.TAG_LEN) malformed("BLE.ciphertext")
        return crypto.openGcm(key, frame.payload, null)
    }

    fun chunks(frame: BleFrame, mtu: Int): List<ByteArray> {
        val maximum = minOf(mtu - 3, 512)
        if (maximum < 2) mtuError()
        if (frame.payload.size <= TLV_MAX) {
            val packet = single(frame)
            if (packet.size <= maximum) return listOf(packet)
        }
        if (BleCommands.shortHeader(frame.command)) mtuError()
        val chunkLimit = minOf(maximum - HEADER_SIZE, ENCRYPTED_CHUNK)
        if (chunkLimit < 1) mtuError()
        val payload = fragmentPayload(frame, chunkLimit)
        val count = (payload.size + chunkLimit - 1) / chunkLimit
        if (count > 256) malformed("BLE.fragmentCount")
        val source = payload.wireSource()
        return List(count) { index ->
            val piece = source.readByteArray(minOf(source.size, chunkLimit.toLong()).toInt())
            framed(frame.command, count - 1, index, frame.flags, piece)
        }
    }

    private fun fragmentPayload(frame: BleFrame, chunkLimit: Int): ByteArray {
        // The single plain C3 TLV needs its own type and length on every fragment.
        if (frame.command != BleCommands.CONFIGURATION_FINAL || frame.flags != PLAIN) return frame.payload
        val valueLimit = chunkLimit - BleTlvChunk.HEADER_SIZE
        if (valueLimit >= TLV_MAX) return frame.payload
        if (valueLimit < 1) mtuError()
        return encodeTlvs(decodeTlvs(frame.payload), valueLimit)
    }

    fun result(payload: ByteArray): BleResult {
        val value = if (payload.size == 2) payload else decodeTlvs(payload).firstOrNull()?.value
        if (value == null || value.size < 2) malformed("BLE.receiveResult")
        val source = value.wireSource()
        return BleResult(source.readOctet(), source.readOctet())
    }

    fun checkResult(code: Int) {
        if (code != 0) throw ProtocolException("0x" + code.toString(16).padStart(2, '0'), Problem.PROTOCOL)
    }

    internal fun parse(bytes: ByteArray): BlePackage {
        if (bytes.size < 2) malformed("BLE.header")
        val command = bytes[1].toInt() and 0xff
        if (bytes.size <= HEADER_SIZE) {
            val flags = if (bytes.size >= HEADER_SIZE) bytes[5].toInt() and 0xff else PLAIN
            if (flags !in PLAIN..ENCRYPTED) malformed("BLE.flags")
            return BlePackage(command, flags, 0, 0, ByteArray(0))
        }
        val packages = bytes[3].toInt() and 0xff
        val index = bytes[4].toInt() and 0xff
        val flags = bytes[5].toInt() and 0xff
        val count = if (packages == 0) 1 else packages + 1
        if (flags !in PLAIN..ENCRYPTED || index >= count) malformed("BLE.fragment")
        return BlePackage(command, flags, packages, index, bytes.copyOfRange(HEADER_SIZE, bytes.size))
    }

    private fun single(frame: BleFrame): ByteArray = if (BleCommands.shortHeader(frame.command)) {
        wireBytes {
            writeOctet(BleCommands.SERVICE_ID)
            writeOctet(frame.command)
            if (frame.payload.isNotEmpty()) write(frame.payload)
        }
    } else {
        framed(frame.command, 0, 0, frame.flags, frame.payload)
    }

    private fun framed(command: Int, packages: Int, index: Int, flags: Int, payload: ByteArray) = wireBytes {
        require(command in 0..255 && packages in 0..255 && index in 0..255 && flags in PLAIN..ENCRYPTED)
        writeOctet(BleCommands.SERVICE_ID)
        writeOctet(command)
        writeOctet(BleCommands.CONFIG_TYPE)
        writeOctet(packages)
        writeOctet(index)
        writeOctet(flags)
        write(payload)
    }

    private fun mtuError(): Nothing = throw ProtocolException("BLE_MTU", Problem.OFFLINE)
}

class BleResult(val source: Int, val code: Int)

/** Physical TLV record: type (1 B), length (1 B), value (up to 200 B). */
internal class BleTlvChunk(val type: Int, val value: ByteArray) {
    val size get() = value.size + HEADER_SIZE

    fun serialize(sink: Sink) {
        require(type in 0..255 && value.size <= BleFrames.TLV_MAX)
        sink.writeOctet(type)
        sink.writeOctet(value.size)
        sink.write(value)
    }

    companion object {
        const val HEADER_SIZE = 2

        fun parse(source: Source): BleTlvChunk {
            if (!source.request(HEADER_SIZE.toLong())) malformed("BLE.TLV.header")
            val type = source.readOctet()
            val size = source.readOctet()
            if (!source.request(size.toLong())) malformed("BLE.TLV.length")
            return BleTlvChunk(type, source.readByteArray(size))
        }
    }
}

internal class BlePackage(val command: Int, val flags: Int, val packages: Int, val index: Int, val piece: ByteArray)

/** Notifications are complete packages. packageTotal 0 is one package; otherwise byte[3] is count−1. */
class BleFrameAssembler {
    private var assembly: Assembly? = null

    fun accept(bytes: ByteArray): BleFrame? {
        val packet = BleFrames.parse(bytes)
        if (packet.packages == 0) return BleFrame(packet.command, packet.flags, packet.piece)
        val count = packet.packages + 1
        val current = assembly
        val pending = current ?: Assembly(packet.command, packet.flags, count).also { assembly = it }
        if (pending.command != packet.command || pending.flags != packet.flags || pending.pieces.size != count) {
            malformed("BLE.fragmentSeries")
        }
        val old = pending.pieces[packet.index]
        if (old != null && !old.contentEquals(packet.piece)) malformed("BLE.fragmentDuplicate")
        pending.pieces[packet.index] = packet.piece
        if (pending.pieces.any { it == null }) return null
        assembly = null
        return BleFrame(packet.command, packet.flags, wireBytes { pending.pieces.forEach { write(checkNotNull(it)) } })
    }

    private class Assembly(val command: Int, val flags: Int, count: Int) {
        val pieces = arrayOfNulls<ByteArray>(count)
    }
}
