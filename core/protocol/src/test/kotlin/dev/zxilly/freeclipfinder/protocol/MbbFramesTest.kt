package dev.zxilly.freeclipfinder.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MbbFramesTest {
    @Test fun encodesAndDecodesSingleMbbFrameWithXmodemCrc() {
        val cmd = MbbFrames.getOfflineInfoCommand()
        assertArrayEquals(byteArrayOf(43, 175.toByte(), 1, 1, 1, 2, 1, 0), cmd)
        val encoded = MbbFrames.encode(cmd)
        assertEquals(0x5A, encoded[0].toInt() and 0xFF)
        assertEquals(0x00, encoded[1].toInt() and 0xFF)
        assertEquals(cmd.size + 1, encoded[2].toInt() and 0xFF)
        assertEquals(0x00, encoded[3].toInt() and 0xFF)
        assertTrue(MbbFrames.verifyCrc(encoded))

        val decoder = MbbStreamDecoder()
        val firstHalf = encoded.copyOfRange(0, 5)
        val secondHalf = encoded.copyOfRange(5, encoded.size)
        assertTrue(decoder.feed(byteArrayOf(0x01, 0x02) + firstHalf).isEmpty())
        val decoded = decoder.feed(secondHalf)
        assertEquals(1, decoded.size)
        assertArrayEquals(cmd, decoded.single())
    }

    @Test fun parsesOfflineFindInfoAndReversesMac() {
        val boxFid = "BOXFID0000000000000001".encodeToByteArray()
        val leftFid = "LEFTFID000000000000002".encodeToByteArray()
        val rawMac = byteArrayOf(0xFF.toByte(), 0xEE.toByte(), 0xDD.toByte(), 0xCC.toByte(), 0xBB.toByte(), 0xAA.toByte())
        val payload = byteArrayOf(
            43, 175.toByte(),
            1, 1, 1,
            2, 1, 3, // currentItem = BOX
            4, 1, 0, // box activated = false
            6, boxFid.size.toByte(), *boxFid,
            7, 6, *rawMac,
            8, 1, 0, // readyStatus = 0 (ready)
            9, 1, 1, // workingMode = 1
            2, 1, 1, // currentItem = LEFT
            3, 1, 1, // left connected = true
            4, 1, 1, // left activated = true
            6, leftFid.size.toByte(), *leftFid
        )
        assertEquals(MbbFrames.SUBCMD_GET_INFO, MbbFrames.subcommand(payload))
        val info = MbbFrames.parseOfflineFindInfo(payload)
        assertEquals("AA:BB:CC:DD:EE:FF", info.findNetworkMac)
        assertTrue(info.isReady)
        assertEquals(1, info.workingMode)
        assertFalse(info.boxActivated)
        assertTrue(info.leftActivated)
        assertTrue(info.leftConnected)
        assertEquals("BOXFID0000000000000001", info.boxFid)
        assertEquals("LEFTFID000000000000002", info.leftFid)
    }

    @Test fun parsesOfflineFindSwitchAndUrl() {
        val switchPayload = byteArrayOf(
            43, 175.toByte(),
            1, 1, 5,
            2, 1, 1, 65, 1, 1,
            2, 1, 2, 65, 1, 0,
            2, 1, 3, 65, 1, 1
        )
        val state = MbbFrames.parseOfflineFindSwitch(switchPayload)
        assertTrue(state.leftEnabled)
        assertFalse(state.rightEnabled)
        assertTrue(state.boxEnabled)
        assertTrue(state.anyEnabled)

        val urlBytes = "https://example.invalid/fn?id=ZAAS&fnv=02".encodeToByteArray()
        val urlPayload = byteArrayOf(
            43, 175.toByte(),
            1, 1, 2,
            2, 1, 3,
            17, urlBytes.size.toByte(), *urlBytes
        )
        val parsedUrl = MbbFrames.parseOfflineFindUrl(urlPayload)
        assertEquals(MbbFrames.ITEM_BOX, parsedUrl.itemType)
        assertEquals("https://example.invalid/fn?id=ZAAS&fnv=02", parsedUrl.url)
    }
}
