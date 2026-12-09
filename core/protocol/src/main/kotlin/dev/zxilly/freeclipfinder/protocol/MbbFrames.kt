package dev.zxilly.freeclipfinder.protocol

import java.util.Locale

data class MbbTlv(val type: Int, val value: ByteArray) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MbbTlv) return false
        return type == other.type && value.contentEquals(other.value)
    }

    override fun hashCode(): Int = 31 * type + value.contentHashCode()
}

data class OfflineFindInfo(
    val findNetworkMac: String = "",
    val readyStatus: Int = -1,
    val workingMode: Int = -1,
    val boxVersion: String = "",
    val leftConnected: Boolean = false,
    val rightConnected: Boolean = false,
    val leftActivated: Boolean = false,
    val rightActivated: Boolean = false,
    val boxActivated: Boolean = false,
    val leftFid: String = "",
    val rightFid: String = "",
    val boxFid: String = "",
    val leftUid: String = "",
    val rightUid: String = "",
    val boxUid: String = "",
    val leftBindFid: String = "",
    val rightBindFid: String = "",
    val boxBindFid: String = ""
) {
    val isReady: Boolean get() = readyStatus == 0
    val anyActivated: Boolean get() = leftActivated || rightActivated || boxActivated
    val allActivated: Boolean get() = leftActivated && rightActivated && boxActivated
}

data class OfflineFindSwitchState(
    val leftEnabled: Boolean = false,
    val rightEnabled: Boolean = false,
    val boxEnabled: Boolean = false
) {
    val anyEnabled: Boolean get() = leftEnabled || rightEnabled || boxEnabled
}

data class OfflineFindUrl(
    val itemType: Int = 0,
    val url: String = ""
)

/**
 * Huawei Audio MBB 0x5A framing and OfflineFind commands (SERVICE=43, CMD=175).
 * Matches HarmonyOS AudioAccessoryManager (aam.abc OfflineFindMbb / OfflineFindHelper)
 * and Android SmartAudio (MbbDataHelper + ProtocolUtils).
 */
object MbbFrames {
    const val SOF: Int = 0x5A
    const val SERVICE_INTELLIGENT: Int = 43
    const val CMD_OFFLINE_FIND: Int = 175
    const val SUBCMD_GET_INFO: Int = 1
    const val SUBCMD_GET_URL: Int = 2
    const val SUBCMD_SET_SWITCH: Int = 4
    const val SUBCMD_GET_SWITCH: Int = 5

    const val ITEM_ALL: Int = 0
    const val ITEM_LEFT: Int = 1
    const val ITEM_RIGHT: Int = 2
    const val ITEM_BOX: Int = 3

    private const val MAX_SINGLE_PAYLOAD = 1018

    /** Matches MbbDataHelper.c (single frame): [0x5A, HI(len+1), LO(len+1), 0x00, ...payload, CRC_HI, CRC_LO]. */
    fun encode(payload: ByteArray): ByteArray {
        require(payload.size in 2..MAX_SINGLE_PAYLOAD) { "MBB single frame payload size out of range: ${payload.size}" }
        val frame = ByteArray(payload.size + 6)
        val lengthField = payload.size + 1
        frame[0] = SOF.toByte()
        frame[1] = ((lengthField ushr 8) and 0xFF).toByte()
        frame[2] = (lengthField and 0xFF).toByte()
        frame[3] = 0
        payload.copyInto(frame, destinationOffset = 4)
        val crc = crc16Xmodem(frame, frame.size - 2)
        frame[frame.size - 2] = ((crc ushr 8) and 0xFF).toByte()
        frame[frame.size - 1] = (crc and 0xFF).toByte()
        return frame
    }

    /** Matches ProtocolUtils.g (CRC-16/XMODEM, poly 0x1021, init 0x0000, MSB-first). */
    fun crc16Xmodem(data: ByteArray, length: Int = data.size): Int {
        var crc = 0
        for (i in 0 until length) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) {
                    ((crc shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
        }
        return crc and 0xFFFF
    }

    fun verifyCrc(frame: ByteArray): Boolean = frame.size >= 6 && crc16Xmodem(frame, frame.size) == 0

    /** Matches ProtocolUtils.parseTLV(payload, startIndex): 1-byte or 2-byte big-endian base-128 length. */
    fun parseTlvs(payload: ByteArray, startIndex: Int = 2): List<MbbTlv> {
        if (payload.size < startIndex + 2) return emptyList()
        val result = mutableListOf<MbbTlv>()
        var offset = startIndex
        while (offset <= payload.size - 2) {
            val type = payload[offset].toInt() and 0xFF
            val lenByte = payload[offset + 1].toInt() and 0xFF
            val length: Int
            val valueStart: Int
            if ((lenByte and 0x80) != 0) {
                if (offset + 2 >= payload.size) break
                length = ((lenByte and 0x7F) shl 7) + (payload[offset + 2].toInt() and 0x7F)
                valueStart = offset + 3
            } else {
                length = lenByte and 0x7F
                valueStart = offset + 2
            }
            val end = minOf(valueStart + length, payload.size)
            val value = if (valueStart <= end) payload.copyOfRange(valueStart, end) else ByteArray(0)
            result += MbbTlv(type, value)
            offset = end
        }
        return result
    }

    fun getOfflineInfoCommand(): ByteArray = byteArrayOf(
        SERVICE_INTELLIGENT.toByte(),
        CMD_OFFLINE_FIND.toByte(),
        1,
        1,
        SUBCMD_GET_INFO.toByte(),
        2,
        1,
        0
    )

    fun getOfflineUrlCommand(itemType: Int = ITEM_BOX): ByteArray = byteArrayOf(
        SERVICE_INTELLIGENT.toByte(),
        CMD_OFFLINE_FIND.toByte(),
        1,
        1,
        SUBCMD_GET_URL.toByte(),
        2,
        1,
        itemType.toByte()
    )

    fun setOfflineSwitchCommand(enabled: Boolean): ByteArray = byteArrayOf(
        SERVICE_INTELLIGENT.toByte(),
        CMD_OFFLINE_FIND.toByte(),
        1,
        1,
        SUBCMD_SET_SWITCH.toByte(),
        2,
        1,
        0,
        49,
        1,
        if (enabled) 1 else 0
    )

    fun getOfflineSwitchCommand(): ByteArray = byteArrayOf(
        SERVICE_INTELLIGENT.toByte(),
        CMD_OFFLINE_FIND.toByte(),
        1,
        1,
        SUBCMD_GET_SWITCH.toByte(),
        2,
        1,
        0
    )

    fun subcommand(payload: ByteArray): Int? {
        if (payload.size < 5) return null
        if ((payload[0].toInt() and 0xFF) != SERVICE_INTELLIGENT) return null
        if ((payload[1].toInt() and 0xFF) != CMD_OFFLINE_FIND) return null
        return payload[4].toInt() and 0xFF
    }

    /** Matches OfflineFindHelper.parseOfflineFindInfo + parseTLVOfflineFindInfo. */
    fun parseOfflineFindInfo(payload: ByteArray): OfflineFindInfo {
        var currentItem = 0
        var mac = ""
        var readyStatus = -1
        var workingMode = -1
        var boxVersion = ""
        var leftConnected = false
        var rightConnected = false
        var leftActivated = false
        var rightActivated = false
        var boxActivated = false
        var leftFid = ""
        var rightFid = ""
        var boxFid = ""
        var leftUid = ""
        var rightUid = ""
        var boxUid = ""
        var leftBindFid = ""
        var rightBindFid = ""
        var boxBindFid = ""

        for (tlv in parseTlvs(payload, startIndex = 2)) {
            when (tlv.type) {
                2 -> if (tlv.value.size == 1) currentItem = tlv.value[0].toInt() and 0xFF

                3 -> if (tlv.value.size == 1) {
                    val connected = (tlv.value[0].toInt() and 0xFF) == 1
                    when (currentItem) {
                        ITEM_LEFT -> leftConnected = connected
                        ITEM_RIGHT -> rightConnected = connected
                    }
                }

                4 -> if (tlv.value.size == 1) {
                    val activated = (tlv.value[0].toInt() and 0xFF) == 1
                    when (currentItem) {
                        ITEM_LEFT -> leftActivated = activated
                        ITEM_RIGHT -> rightActivated = activated
                        ITEM_BOX -> boxActivated = activated
                    }
                }

                5 -> {
                    val uid = cleanAscii(tlv.value)
                    when (currentItem) {
                        ITEM_LEFT -> leftUid = uid
                        ITEM_RIGHT -> rightUid = uid
                        ITEM_BOX -> boxUid = uid
                    }
                }

                6 -> {
                    val fid = cleanAscii(tlv.value)
                    when (currentItem) {
                        ITEM_LEFT -> leftFid = fid
                        ITEM_RIGHT -> rightFid = fid
                        ITEM_BOX -> boxFid = fid
                    }
                }

                7 -> if (tlv.value.size == 6) {
                    mac = reverseMac(tlv.value)
                }

                8 -> if (tlv.value.size == 1) readyStatus = tlv.value[0].toInt() and 0xFF

                9 -> if (tlv.value.size == 1) workingMode = tlv.value[0].toInt() and 0xFF

                10 -> boxVersion = cleanAscii(tlv.value)

                11 -> {
                    val bindFid = cleanAscii(tlv.value)
                    when (currentItem) {
                        ITEM_LEFT -> leftBindFid = bindFid
                        ITEM_RIGHT -> rightBindFid = bindFid
                        ITEM_BOX -> boxBindFid = bindFid
                    }
                }
            }
        }
        return OfflineFindInfo(
            findNetworkMac = mac,
            readyStatus = readyStatus,
            workingMode = workingMode,
            boxVersion = boxVersion,
            leftConnected = leftConnected,
            rightConnected = rightConnected,
            leftActivated = leftActivated,
            rightActivated = rightActivated,
            boxActivated = boxActivated,
            leftFid = leftFid,
            rightFid = rightFid,
            boxFid = boxFid,
            leftUid = leftUid,
            rightUid = rightUid,
            boxUid = boxUid,
            leftBindFid = leftBindFid,
            rightBindFid = rightBindFid,
            boxBindFid = boxBindFid
        )
    }

    /** Matches OfflineFindHelper.parseOfflineFindSwitch. */
    fun parseOfflineFindSwitch(payload: ByteArray): OfflineFindSwitchState {
        var currentItem = 0
        var left = false
        var right = false
        var box = false
        for (tlv in parseTlvs(payload, startIndex = 2)) {
            when (tlv.type) {
                2 -> if (tlv.value.size == 1) currentItem = tlv.value[0].toInt() and 0xFF

                65 -> if (tlv.value.isNotEmpty()) {
                    val enabled = (tlv.value[0].toInt() and 0xFF) == 1
                    when (currentItem) {
                        ITEM_LEFT -> left = enabled
                        ITEM_RIGHT -> right = enabled
                        ITEM_BOX -> box = enabled
                    }
                }
            }
        }
        return OfflineFindSwitchState(leftEnabled = left, rightEnabled = right, boxEnabled = box)
    }

    /** Matches OfflineFindHelper.parseOfflineFindUrl. */
    fun parseOfflineFindUrl(payload: ByteArray): OfflineFindUrl {
        var itemType = 0
        var url = ""
        for (tlv in parseTlvs(payload, startIndex = 2)) {
            when (tlv.type) {
                2 -> if (tlv.value.size == 1) itemType = tlv.value[0].toInt() and 0xFF
                17 -> if (tlv.value.isNotEmpty()) url = cleanAscii(tlv.value)
            }
        }
        return OfflineFindUrl(itemType = itemType, url = url)
    }

    /** Matches ByteConvertUtils.byte2MacStringReverse().toUpperCase(). */
    fun reverseMac(bytes: ByteArray): String {
        require(bytes.size == 6)
        return bytes.reversedArray().joinToString(":") { "%02X".format(Locale.US, it.toInt() and 0xFF) }
    }

    private fun cleanAscii(bytes: ByteArray): String = bytes.decodeToString().replace("\u0000", "").trim()
}

/** Stateful stream decoder for Huawei 0x5A MBB single and multi-frame packets. */
class MbbStreamDecoder {
    private var buffer = ByteArray(0)
    private val fragments = mutableListOf<ByteArray>()

    fun feed(chunk: ByteArray): List<ByteArray> {
        if (chunk.isEmpty()) return emptyList()
        buffer += chunk
        val payloads = mutableListOf<ByteArray>()
        while (buffer.isNotEmpty()) {
            val sofIndex = buffer.indexOfFirst { (it.toInt() and 0xFF) == MbbFrames.SOF }
            if (sofIndex < 0) {
                buffer = ByteArray(0)
                break
            }
            if (sofIndex > 0) {
                buffer = buffer.copyOfRange(sofIndex, buffer.size)
            }
            if (buffer.size < 6) break
            val lengthField = ((buffer[1].toInt() and 0xFF) shl 8) or (buffer[2].toInt() and 0xFF)
            val totalLength = lengthField + 5
            if (totalLength < 6 || totalLength > 1030) {
                buffer = buffer.copyOfRange(1, buffer.size)
                continue
            }
            if (buffer.size < totalLength) break
            val frame = buffer.copyOfRange(0, totalLength)
            if (!MbbFrames.verifyCrc(frame)) {
                buffer = buffer.copyOfRange(1, buffer.size)
                continue
            }
            buffer = buffer.copyOfRange(totalLength, buffer.size)
            val flag = frame[3].toInt() and 0xFF
            when (flag) {
                0 -> {
                    fragments.clear()
                    payloads += frame.copyOfRange(4, frame.size - 2)
                }

                1 -> {
                    fragments.clear()
                    if (frame.size > 7) fragments += frame.copyOfRange(5, frame.size - 2)
                }

                2 -> {
                    if (fragments.isNotEmpty() && frame.size > 7) {
                        fragments += frame.copyOfRange(5, frame.size - 2)
                    }
                }

                3 -> {
                    if (fragments.isNotEmpty() && frame.size > 7) {
                        fragments += frame.copyOfRange(5, frame.size - 2)
                        val combined = ByteArray(fragments.sumOf(ByteArray::size))
                        var pos = 0
                        for (part in fragments) {
                            part.copyInto(combined, pos)
                            pos += part.size
                        }
                        fragments.clear()
                        payloads += combined
                    }
                }
            }
        }
        return payloads
    }
}
