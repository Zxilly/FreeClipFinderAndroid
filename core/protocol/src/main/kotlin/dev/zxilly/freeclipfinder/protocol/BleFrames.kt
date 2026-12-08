package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.io.Buffer
import kotlinx.io.readByteArray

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

    fun encode(frame: BleFrame): ByteArray = wireBytes {
        frame.header().serialize(this)
        write(frame.payload)
    }

    fun decode(bytes: ByteArray): BleFrame {
        val source = bytes.wireSource()
        val header = BleHeader.parse(source)
        if (header.length.toLong() != source.size || header.sequence >= 200) malformed("BLE.length")
        if (header.flags !in PLAIN..ENCRYPTED) malformed("BLE.flags")
        return BleFrame(header.sequence, header.command, header.flags, source.readByteArray(header.length))
    }

    fun encodeTlvs(tlvs: List<Tlv>): ByteArray = wireBytes {
        for (tlv in tlvs) {
            val source = tlv.value.wireSource()
            do {
                val value = source.readByteArray(minOf(source.size, TLV_MAX.toLong()).toInt())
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

    fun seal(sequence: Int, command: Int, plaintext: ByteArray, crypto: PairingCrypto, key: ByteArray?): BleFrame = if (key == null) {
        BleFrame(sequence, command, PLAIN, plaintext)
    } else {
        BleFrame(sequence, command, ENCRYPTED, crypto.gcm(key, plaintext, null))
    }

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
            val source = frame.payload.wireSource()
            return List(count) { index ->
                val piece = source.readByteArray(minOf(source.size, ENCRYPTED_CHUNK.toLong()).toInt())
                val fragment = BleEncryptedFragment(count, index, frame.flags, piece).serialize()
                encode(BleFrame(if (index == 0) frame.sequence else nextSequence(), frame.command, frame.flags, fragment))
                    .also { if (it.size > maximum) mtuError() }
            }
        }
        if (frame.payload.size + HEADER_SIZE <= maximum) return listOf(encode(frame))
        if (frame.flags != PLAIN) mtuError()
        return buildList {
            val source = frame.payload.wireSource()
            val part = Buffer()
            frame.header().serialize(part)
            while (!source.exhausted()) {
                val chunk = BleTlvChunk.parse(source)
                if (chunk.size > maximum) mtuError()
                if (part.size + chunk.size > maximum) add(part.readByteArray())
                chunk.serialize(part)
            }
            add(part.readByteArray())
        }
    }

    fun result(payload: ByteArray): BleResult {
        val value = if (payload.size == 2) payload else decodeTlvs(payload).singleOrNull()?.value
        if (value == null || value.size != 2) malformed("BLE.receiveResult")
        val source = value.wireSource()
        return BleResult(source.readOctet(), source.readOctet())
    }

    fun checkResult(code: Int) {
        if (code != 0) throw ProtocolException("0x" + code.toString(16).padStart(2, '0'), Problem.PROTOCOL)
    }

    private fun BleFrame.header() = BleHeader(sequence, command, payload.size, flags)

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
        val fragment = BleEncryptedFragment.parse(frame.payload)
        val count = fragment.count
        val index = fragment.index
        val size = fragment.piece.size
        if (index >= count || fragment.flags != frame.flags || size > BleFrames.ENCRYPTED_CHUNK ||
            (index < count - 1 && size != BleFrames.ENCRYPTED_CHUNK) ||
            (count == 1 && size <= BleFrames.TLV_MAX)
        ) {
            malformed("BLE.fragment")
        }
        val pending = current ?: Assembly(frame.command, frame.flags, count, frame.sequence).also { assembly = it }
        if (pending.command != frame.command || pending.flags != frame.flags || pending.pieces.size != count) malformed("BLE.fragmentSeries")
        val piece = fragment.piece
        val old = pending.pieces[index]
        if (old != null && !old.contentEquals(piece)) malformed("BLE.fragmentDuplicate")
        pending.pieces[index] = piece
        if (index == 0) pending.sequence = frame.sequence
        if (pending.pieces.any { it == null }) return null
        val joined = wireBytes { pending.pieces.forEach { write(checkNotNull(it)) } }
        assembly = null
        return BleFrame(pending.sequence, frame.command, frame.flags, joined)
    }

    private class Assembly(val command: Int, val flags: Int, count: Int, var sequence: Int) {
        val pieces = arrayOfNulls<ByteArray>(count)
    }
}
