package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.PairingKey
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import java.util.Locale
import java.util.zip.CRC32
import kotlinx.io.Buffer
import kotlinx.io.readByteArray

/**
 * Ultra-compact lossless codec for transferring [PairingKey] records between devices via QR code.
 *
 * Format: `"FCK2:" + Base45(body + crc32be4)` (pure QR Alphanumeric charset -> 5.5 bits/char).
 * Size reductions over naive serialization:
 * - Omits 57-byte P-224 public key `keyP` whenever it equals `skc * G` (recomputed on import).
 * - Deduplicates shared group metadata (`sn`, `mac`, `uid`, `n`, `r`, `mkOs`, timestamps, model).
 * - References `sn` by item index when `sn` matches one of the group's `fid`s.
 * - Packs standard `XX:XX:XX:XX:XX:XX` MAC strings into 6 raw bytes.
 * - Uses varints for lengths and ZigZag delta encoding for `bindTime - pairingTime * 1000`.
 */
object PairingKeyTransfer {
    const val PREFIX = "FCK2:"
    private const val VERSION: Byte = 2
    private const val MAX_GROUPS = 64
    private const val MAX_ITEMS_PER_GROUP = 64
    private const val MAX_FIELD_BYTES = 1024

    private const val GROUP_FLAG_UID = 0x01
    private const val GROUP_FLAG_MKOS = 0x02
    private const val GROUP_FLAG_MAC_BIN = 0x04
    private const val GROUP_FLAG_SN_INDEX = 0x08

    private const val ITEM_FLAG_SKC = 0x01
    private const val ITEM_FLAG_DERIVE_KEYP = 0x02
    private const val ITEM_FLAG_RAW_KEYP = 0x04

    private val crypto = PairingCrypto()

    fun encode(keys: List<PairingKey>): String {
        if (keys.isEmpty()) throw ProtocolException("PAIRING_KEY_EMPTY", Problem.MISSING)
        val grouped = LinkedHashMap<GroupMeta, MutableList<PairingKey>>()
        for (key in keys) {
            val meta = GroupMeta(
                sn = key.sn,
                mac = key.mac,
                productId = key.productId,
                displayName = key.displayName,
                bindTime = key.bindTime,
                pairingTime = key.pairingTime,
                n = BytesKey(key.n),
                r = BytesKey(key.r),
                uid = key.uid?.let(::BytesKey),
                mkOs = key.mkOs?.let(::BytesKey)
            )
            grouped.getOrPut(meta) { mutableListOf() }.add(key)
        }
        val body = Buffer()
        body.writeByte(VERSION)
        body.writeVarUInt(grouped.size)
        for ((meta, items) in grouped) {
            val macBytes = parseMacBytes(meta.mac)
            val snIndex = items.indexOfFirst { it.fid == meta.sn }
            var flags = 0
            if (meta.uid != null) flags = flags or GROUP_FLAG_UID
            if (meta.mkOs != null) flags = flags or GROUP_FLAG_MKOS
            if (macBytes != null) flags = flags or GROUP_FLAG_MAC_BIN
            if (snIndex >= 0) flags = flags or GROUP_FLAG_SN_INDEX
            body.writeByte(flags.toByte())

            if (snIndex >= 0) {
                body.writeVarUInt(snIndex)
            } else {
                body.writeSizedUtf8(meta.sn)
            }
            if (macBytes != null) {
                body.write(macBytes)
            } else {
                body.writeSizedUtf8(meta.mac)
            }
            body.writeSizedUtf8(meta.productId)
            body.writeSizedUtf8(meta.displayName)
            body.writeVarULong(meta.pairingTime)
            body.writeVarSLong(meta.bindTime - meta.pairingTime * 1000L)
            body.writeSizedBytes(meta.n.bytes)
            body.writeSizedBytes(meta.r.bytes)
            meta.uid?.let { body.writeSizedBytes(it.bytes) }
            meta.mkOs?.let { body.writeSizedBytes(it.bytes) }

            body.writeVarUInt(items.size)
            for (item in items) {
                body.writeSizedUtf8(item.fid)
                body.writeSizedBytes(item.mkTO)
                val skc = item.skc
                val keyP = item.keyP
                val derivableKeyP = skc != null && keyP != null && canDeriveKeyP(skc, keyP)
                var itemFlags = 0
                if (skc != null) itemFlags = itemFlags or ITEM_FLAG_SKC
                if (derivableKeyP) {
                    itemFlags = itemFlags or ITEM_FLAG_DERIVE_KEYP
                } else if (keyP != null) {
                    itemFlags = itemFlags or ITEM_FLAG_RAW_KEYP
                }
                body.writeByte(itemFlags.toByte())
                if (skc != null) body.writeSizedBytes(skc)
                if (!derivableKeyP && keyP != null) body.writeSizedBytes(keyP)
            }
        }
        val bodyBytes = body.readByteArray()
        val packet = Buffer().apply {
            write(bodyBytes)
            writeInt(crc32(bodyBytes))
        }.readByteArray()
        return PREFIX + Base45.encode(packet)
    }

    fun decode(raw: String, ownerId: String?): List<PairingKey> {
        val text = raw.trim('\r', '\n', '\t')
        if (!text.startsWith(PREFIX)) throw invalid("missing prefix")
        val encoded = text.substring(PREFIX.length)
        if (encoded.isEmpty()) throw invalid("empty payload")
        val packet = Base45.decode(encoded)
        if (packet.size < 6) throw invalid("truncated packet")
        val bodyBytes = packet.copyOfRange(0, packet.size - 4)
        val expectedCrc = ((packet[packet.size - 4].toInt() and 0xFF) shl 24) or
            ((packet[packet.size - 3].toInt() and 0xFF) shl 16) or
            ((packet[packet.size - 2].toInt() and 0xFF) shl 8) or
            (packet[packet.size - 1].toInt() and 0xFF)
        if (crc32(bodyBytes) != expectedCrc) throw invalid("checksum mismatch")

        val source = Buffer().apply { write(bodyBytes) }
        val version = source.readByteSafe()
        if (version != VERSION) throw invalid("unsupported version")
        val groupCount = source.readVarUIntSafe()
        if (groupCount !in 1..MAX_GROUPS) throw invalid("invalid group count")

        val result = mutableListOf<PairingKey>()
        repeat(groupCount) {
            val flags = source.readByteSafe().toInt() and 0xFF
            val knownGroupFlags = GROUP_FLAG_UID or GROUP_FLAG_MKOS or GROUP_FLAG_MAC_BIN or GROUP_FLAG_SN_INDEX
            if ((flags and knownGroupFlags.inv()) != 0) throw invalid("unknown group flags")

            val snIndex = if ((flags and GROUP_FLAG_SN_INDEX) != 0) source.readVarUIntSafe() else -1
            val rawSn = if (snIndex < 0) source.readSizedUtf8Safe() else ""
            val mac = if ((flags and GROUP_FLAG_MAC_BIN) != 0) {
                source.requireAvailable(6)
                formatMacBytes(source.readByteArray(6))
            } else {
                source.readSizedUtf8Safe()
            }
            val productId = source.readSizedUtf8Safe()
            val displayName = source.readSizedUtf8Safe()
            val pairingTime = source.readVarULongSafe()
            val bindTime = pairingTime * 1000L + source.readVarSLongSafe()
            val n = source.readSizedBytesSafe()
            val r = source.readSizedBytesSafe()
            val uid = if ((flags and GROUP_FLAG_UID) != 0) source.readSizedBytesSafe() else null
            val mkOs = if ((flags and GROUP_FLAG_MKOS) != 0) source.readSizedBytesSafe() else null

            val itemCount = source.readVarUIntSafe()
            if (itemCount !in 1..MAX_ITEMS_PER_GROUP) throw invalid("invalid item count")
            if (snIndex >= itemCount) throw invalid("invalid sn index")

            val parsedItems = ArrayList<ParsedItem>(itemCount)
            repeat(itemCount) {
                val fid = source.readSizedUtf8Safe()
                if (fid.isBlank()) throw invalid("blank fid")
                val mkTO = source.readSizedBytesSafe()
                val itemFlags = source.readByteSafe().toInt() and 0xFF
                val knownItemFlags = ITEM_FLAG_SKC or ITEM_FLAG_DERIVE_KEYP or ITEM_FLAG_RAW_KEYP
                if ((itemFlags and knownItemFlags.inv()) != 0) throw invalid("unknown item flags")
                val hasSkc = (itemFlags and ITEM_FLAG_SKC) != 0
                val deriveKeyP = (itemFlags and ITEM_FLAG_DERIVE_KEYP) != 0
                val hasRawKeyP = (itemFlags and ITEM_FLAG_RAW_KEYP) != 0
                if (deriveKeyP && hasRawKeyP) throw invalid("conflicting keyP flags")
                val skc = if (hasSkc) source.readSizedBytesSafe() else null
                val keyP = when {
                    deriveKeyP -> {
                        val scalar = skc ?: throw invalid("missing skc for keyP")
                        try {
                            crypto.p224PublicFromPrivate(scalar)
                        } catch (_: ProtocolException) {
                            throw invalid("invalid p224 skc")
                        }
                    }

                    hasRawKeyP -> source.readSizedBytesSafe()

                    else -> null
                }
                parsedItems += ParsedItem(fid = fid, mkTO = mkTO, skc = skc, keyP = keyP)
            }
            val sn = if (snIndex >= 0) parsedItems[snIndex].fid else rawSn
            for (item in parsedItems) {
                result += PairingKey(
                    fid = item.fid,
                    sn = sn,
                    mac = mac,
                    mkTO = item.mkTO,
                    n = n.copyOf(),
                    r = r.copyOf(),
                    bindTime = bindTime,
                    pairingTime = pairingTime,
                    productId = productId,
                    displayName = displayName,
                    uid = uid?.copyOf(),
                    keyP = item.keyP,
                    skc = item.skc,
                    mkOs = mkOs?.copyOf(),
                    ownerId = ownerId
                )
            }
        }
        if (!source.exhausted()) throw invalid("trailing bytes")
        if (result.isEmpty()) throw invalid("no keys")
        return result
    }

    private fun canDeriveKeyP(skc: ByteArray, keyP: ByteArray): Boolean {
        if (skc.size != PairingCrypto.PRIVATE_KEY_224 || keyP.size != PairingCrypto.PUBLIC_KEY_224) return false
        return runCatching { crypto.p224PublicFromPrivate(skc).contentEquals(keyP) }.getOrDefault(false)
    }

    private fun parseMacBytes(mac: String): ByteArray? {
        if (mac.length != 17) return null
        val out = ByteArray(6)
        for (i in 0 until 6) {
            val offset = i * 3
            if (i > 0 && mac[offset - 1] != ':') return null
            val hi = hexUpperNibble(mac[offset]) ?: return null
            val lo = hexUpperNibble(mac[offset + 1]) ?: return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun hexUpperNibble(ch: Char): Int? = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'A'..'F' -> ch - 'A' + 10
        else -> null
    }

    private fun formatMacBytes(bytes: ByteArray): String = bytes.joinToString(":") { b ->
        "%02X".format(Locale.US, b.toInt() and 0xFF)
    }

    private fun crc32(bytes: ByteArray): Int = CRC32().apply { update(bytes) }.value.toInt()

    private fun invalid(reason: String) = ProtocolException("QR_KEY_FORMAT", Problem.FORMAT, reason)

    private fun Buffer.writeVarUInt(value: Int) {
        if (value < 0) throw invalid("negative length")
        writeVarULong(value.toLong())
    }

    private fun Buffer.writeVarULong(value: Long) {
        var remaining = value
        while (true) {
            val low = (remaining and 0x7FL).toInt()
            remaining = remaining ushr 7
            if (remaining == 0L) {
                writeByte(low.toByte())
                return
            }
            writeByte((low or 0x80).toByte())
        }
    }

    private fun Buffer.writeVarSLong(value: Long) {
        val zigzag = (value shl 1) xor (value shr 63)
        writeVarULong(zigzag)
    }

    private fun Buffer.writeSizedBytes(bytes: ByteArray) {
        if (bytes.size > MAX_FIELD_BYTES) throw invalid("field too large")
        writeVarUInt(bytes.size)
        write(bytes)
    }

    private fun Buffer.writeSizedUtf8(value: String) = writeSizedBytes(value.encodeToByteArray())

    private fun Buffer.requireAvailable(count: Long) {
        if (size < count) throw invalid("unexpected EOF")
    }

    private fun Buffer.readByteSafe(): Byte {
        requireAvailable(1)
        return readByte()
    }

    private fun Buffer.readVarULongSafe(): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            val b = readByteSafe().toInt() and 0xFF
            if (shift == 63 && (b and 0x7E) != 0) throw invalid("varint overflow")
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        throw invalid("varint too long")
    }

    private fun Buffer.readVarUIntSafe(): Int {
        val v = readVarULongSafe()
        if (v < 0L || v > Int.MAX_VALUE.toLong()) throw invalid("varuint overflow")
        return v.toInt()
    }

    private fun Buffer.readVarSLongSafe(): Long {
        val zigzag = readVarULongSafe()
        return (zigzag ushr 1) xor -(zigzag and 1L)
    }

    private fun Buffer.readSizedBytesSafe(): ByteArray {
        val len = readVarUIntSafe()
        if (len > MAX_FIELD_BYTES) throw invalid("field too large")
        requireAvailable(len.toLong())
        return readByteArray(len)
    }

    private fun Buffer.readSizedUtf8Safe(): String = readSizedBytesSafe().decodeToString()

    private class BytesKey(val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean = other is BytesKey && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }

    private class ParsedItem(
        val fid: String,
        val mkTO: ByteArray,
        val skc: ByteArray?,
        val keyP: ByteArray?
    )

    private data class GroupMeta(
        val sn: String,
        val mac: String,
        val productId: String,
        val displayName: String,
        val bindTime: Long,
        val pairingTime: Long,
        val n: BytesKey,
        val r: BytesKey,
        val uid: BytesKey?,
        val mkOs: BytesKey?
    )

    internal object Base45 {
        const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"
        private val index = IntArray(128) { -1 }.apply {
            for (i in ALPHABET.indices) this[ALPHABET[i].code] = i
        }

        fun encode(bytes: ByteArray): String {
            val out = StringBuilder((bytes.size * 3 + 1) / 2)
            var i = 0
            while (i + 1 < bytes.size) {
                val value = ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
                val c = value % 45
                val rem = value / 45
                val d = rem % 45
                val e = rem / 45
                out.append(ALPHABET[c]).append(ALPHABET[d]).append(ALPHABET[e])
                i += 2
            }
            if (i < bytes.size) {
                val value = bytes[i].toInt() and 0xFF
                out.append(ALPHABET[value % 45]).append(ALPHABET[value / 45])
            }
            return out.toString()
        }

        fun decode(text: String): ByteArray {
            if (text.length % 3 == 1) throw invalid("invalid base45 length")
            val out = Buffer()
            var i = 0
            while (i < text.length) {
                if (i + 2 < text.length) {
                    val c = charValue(text[i])
                    val d = charValue(text[i + 1])
                    val e = charValue(text[i + 2])
                    val value = c + d * 45 + e * 2025
                    if (value > 0xFFFF) throw invalid("base45 triplet overflow")
                    out.writeByte((value ushr 8).toByte())
                    out.writeByte((value and 0xFF).toByte())
                    i += 3
                } else {
                    val c = charValue(text[i])
                    val d = charValue(text[i + 1])
                    val value = c + d * 45
                    if (value > 0xFF) throw invalid("base45 pair overflow")
                    out.writeByte(value.toByte())
                    i += 2
                }
            }
            return out.readByteArray()
        }

        private fun charValue(ch: Char): Int {
            val code = ch.code
            if (code >= index.size || index[code] < 0) throw invalid("invalid base45 character")
            return index[code]
        }
    }
}
