package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.CoordinateSystem
import dev.zxilly.freeclipfinder.model.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineLocationResolverTest {
    @Test
    fun fusesRecentClusterIgnoresStaleAndOutliers() {
        val now = 1_796_832_000_000L
        val samples = listOf(
            // Old report from 2 hours ago (different district) -> must be ignored
            Coordinates.position(Point(31.1000, 121.3000), CoordinateSystem.WGS84, 15.0, now - 7_200_000L, stale = false),
            // Recent high-accuracy anchor
            Coordinates.position(Point(31.2304, 121.4737), CoordinateSystem.WGS84, 12.0, now - 30_000L, stale = false),
            // Recent nearby lower-accuracy report from second earbud
            Coordinates.position(Point(31.2306, 121.4739), CoordinateSystem.WGS84, 40.0, now, stale = false),
            // Recent wild outlier 2 km away -> must be rejected
            Coordinates.position(Point(31.2500, 121.4900), CoordinateSystem.WGS84, 150.0, now - 10_000L, stale = false)
        )

        val fused = OfflineLocationResolver.fuseCurrentPosition(samples)
        assertNotNull(fused)
        assertEquals(now, fused!!.time)
        assertEquals(12.0, fused.accuracy!!, 0.01)
        // Strongly pulled toward the 12m-accuracy point rather than the 40m or 2km outlier
        assertTrue(fused.wgs84.latitude in 31.23039..31.23045)
        assertTrue(fused.wgs84.longitude in 121.47369..121.47375)
    }

    @Test
    fun rejectedOutlierDoesNotAdvanceTheFixTime() {
        val time = 1_796_832_000_000L
        val positions = listOf(
            Coordinates.position(Point(31.2304, 121.4737), CoordinateSystem.WGS84, 12.0, time, stale = false),
            Coordinates.position(Point(31.2305, 121.4737), CoordinateSystem.WGS84, 20.0, time + 1000, stale = false),
            Coordinates.position(Point(31.2500, 121.4900), CoordinateSystem.WGS84, 150.0, time + 5000, stale = false)
        )
        assertEquals(time + 1000, OfflineLocationResolver.fuseCurrentPosition(positions)?.time)
    }

    @Test
    fun returnsNullForEmptySamples() {
        assertNull(OfflineLocationResolver.fuseCurrentPosition(emptyList()))
    }

    @Test
    fun deriveOfflineKeysTracksSlowAdvancingShortPeriodWeeksLater() {
        val crypto = PairingCrypto()
        val pair = crypto.p224()
        val pairingTime = 1_796_800_000_000L
        val thirtyDaysLater = pairingTime + 30L * PairingCrypto.DAY_MS
        val derived = crypto.deriveOfflineKeys(
            basicPublicKey = pair.publicKey,
            basicSecretKey = pair.privateKey,
            master = ByteArray(16) { 1 },
            fid = "0123456789ABCDEF012345",
            n = ByteArray(32) { 2 },
            r = ByteArray(32) { 3 },
            pairingTime = pairingTime,
            now = thirtyDaysLater,
            hintShortPeriod = 14
        )
        val shortPeriods = derived.filter { it.keyType == 0 }.map { it.period }.toSet()
        assertTrue(3 in shortPeriods)
        assertTrue(14 in shortPeriods)
        assertTrue(40 in shortPeriods)
        val longPeriods = derived.filter { it.keyType == 1 }.map { it.period }.toSet()
        assertTrue(31 in longPeriods)
    }
}
