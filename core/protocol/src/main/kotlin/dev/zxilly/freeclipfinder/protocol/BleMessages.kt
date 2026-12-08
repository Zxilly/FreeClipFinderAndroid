package dev.zxilly.freeclipfinder.protocol

import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.readByteArray
import kotlinx.io.readShortLe
import kotlinx.io.writeShortLe

/** Sequence (1 B), command (1 B), payload length (LE24), flags (1 B). */
internal class BleHeader(val sequence: Int, val command: Int, val length: Int, val flags: Int) {
    fun serialize(sink: Sink) {
        require(sequence in 0..199 && command in 0..255 && flags in BleFrames.PLAIN..BleFrames.ENCRYPTED && length in 0..0xFFFFFF)
        sink.writeOctet(sequence)
        sink.writeOctet(command)
        sink.writeShortLe(length.toShort())
        sink.writeOctet(length ushr 16)
        sink.writeOctet(flags)
    }

    companion object {
        fun parse(source: Source): BleHeader {
            if (!source.request(BleFrames.HEADER_SIZE.toLong())) malformed("BLE.header")
            val sequence = source.readOctet()
            val command = source.readOctet()
            val lowLength = source.readShortLe().toInt() and 0xffff
            val length = lowLength or (source.readOctet() shl 16)
            return BleHeader(sequence, command, length, source.readOctet())
        }
    }
}

/** Physical TLV record: type (1 B), length (1 B), value (up to 200 B). */
internal class BleTlvChunk(val type: Int, val value: ByteArray) {
    val size get() = value.size + 2

    fun serialize(sink: Sink) {
        require(type in 0..255 && value.size <= BleFrames.TLV_MAX)
        sink.writeOctet(type)
        sink.writeOctet(value.size)
        sink.write(value)
    }

    companion object {
        fun parse(source: Source): BleTlvChunk {
            if (!source.request(2)) malformed("BLE.TLV.header")
            val type = source.readOctet()
            val size = source.readOctet()
            if (size > BleFrames.TLV_MAX || !source.request(size.toLong())) malformed("BLE.TLV.length")
            return BleTlvChunk(type, source.readByteArray(size))
        }
    }
}

/** Encrypted fragment prefix: total minus one (1 B), index (1 B), flags (1 B), ciphertext fragment (up to 202 B). */
internal class BleEncryptedFragment(val count: Int, val index: Int, val flags: Int, val piece: ByteArray) {
    fun serialize() = wireBytes {
        writeOctet(count - 1)
        writeOctet(index)
        writeOctet(flags)
        write(piece)
    }

    companion object {
        fun parse(payload: ByteArray): BleEncryptedFragment {
            if (payload.size <= BleFrames.FRAGMENT_HEADER) malformed("BLE.fragment")
            val source = payload.wireSource()
            return BleEncryptedFragment(source.readOctet() + 1, source.readOctet(), source.readOctet(), source.readByteArray())
        }
    }
}
