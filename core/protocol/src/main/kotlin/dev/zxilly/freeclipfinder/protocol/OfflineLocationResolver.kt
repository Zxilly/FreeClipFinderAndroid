package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.CoordinateSystem
import dev.zxilly.freeclipfinder.model.LocationResult
import dev.zxilly.freeclipfinder.model.PairingKey
import dev.zxilly.freeclipfinder.model.Point
import dev.zxilly.freeclipfinder.model.Position
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Resolves Find Network crowdsourced offline locations using local PairingKey material
 * via `findcloud/offline/location/list` + `FNCrypto.decryptTag` (P-224 ECIES + AES-128-GCM),
 * and fuses multi-component / multi-period raw reports into a single best current position.
 */
class OfflineLocationResolver(
    private val network: FindNetworkApi,
    private val crypto: PairingCrypto = PairingCrypto(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend fun locate(keys: List<PairingKey>): LocationResult {
        val now = clock()
        val rawPositions = mutableListOf<Position>()
        var latestBattery: Int? = null
        var latestBatteryTime = -1L

        for (key in keys) {
            val basePub = key.keyP ?: continue
            val baseSk = key.skc ?: continue
            if (basePub.size != PairingCrypto.PUBLIC_KEY_224 || baseSk.size != PairingCrypto.PRIVATE_KEY_224) continue
            val derived = crypto.deriveOfflineKeys(
                basicPublicKey = basePub,
                basicSecretKey = baseSk,
                master = key.mkTO,
                fid = key.fid,
                n = key.n,
                r = key.r,
                pairingTime = key.pairingTime,
                now = now
            )
            try {
                val byHash = derived.associateBy { it.pubKeyHash.uppercase(Locale.US) }
                val queries = derived.map {
                    OfflinePubKeyQuery(
                        createTime = it.createTime,
                        firstSixByte = it.firstSixByte,
                        keyType = it.keyType,
                        pij = it.period,
                        pubKeyHash = it.pubKeyHash
                    )
                }
                val records = network.offlineLocations(key.fid, queries)
                for (record in records) {
                    val match = byHash[record.offlinePublicKey.uppercase(Locale.US)] ?: continue
                    val plainText = runCatching {
                        crypto.decryptOfflineLocation(
                            privateKey = match.privateKey,
                            pubKeyHashHex = record.offlinePublicKey,
                            tagB64 = record.tag,
                            tmpPubB64 = record.tmpPublicKey,
                            encLocationB64 = record.encLocation
                        )
                    }.getOrNull() ?: continue
                    val json = runCatching { wireJson.parseToJsonElement(plainText).objectValue() }.getOrNull() ?: continue
                    val lat = json.text("latitude")?.toDoubleOrNull() ?: continue
                    val lng = json.text("longitude")?.toDoubleOrNull() ?: continue
                    if (lat == 0.0 && lng == 0.0) continue
                    val accuracy = json.text("accuracy")?.toDoubleOrNull()?.takeIf { it >= 0.0 }
                    val time = record.broadcastTime.takeIf { it > 0L }
                    val position = Coordinates.position(
                        original = Point(lat, lng),
                        system = CoordinateSystem.WGS84,
                        accuracy = accuracy,
                        time = time,
                        stale = false
                    )
                    rawPositions += position
                    val battery = parseBatteryPercent(record.battery)
                    if (battery != null && (time ?: 0L) >= latestBatteryTime) {
                        latestBattery = battery
                        latestBatteryTime = time ?: 0L
                    }
                }
            } finally {
                derived.forEach { it.privateKey.fill(0) }
            }
        }

        val fused = fuseCurrentPosition(rawPositions)
        return LocationResult(
            positions = listOfNotNull(fused),
            battery = latestBattery,
            stale = fused == null
        )
    }

    private fun parseBatteryPercent(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        raw.toIntOrNull()?.takeIf { it in 0..100 }?.let { return it }
        return when (raw.lowercase(Locale.US)) {
            "full" -> 100
            "medium" -> 60
            "low" -> 20
            "critical" -> 5
            else -> null
        }
    }

    companion object {
        private const val RECENT_WINDOW_MS = 10 * 60_000L
        private const val ANCHOR_WINDOW_MS = 2 * 60_000L
        private const val OUTLIER_METERS = 300.0
        private const val DEFAULT_ACCURACY_METERS = 50.0
        private const val MIN_ACCURACY_METERS = 10.0
        private const val EARTH_RADIUS_METERS = 6_371_000.0

        /**
         * Fuses multiple crowdsourced reports into a single current position:
         * 1. Keeps reports within 10 minutes of the freshest report.
         * 2. Picks the highest-accuracy anchor near the latest timestamp.
         * 3. Rejects spatial outliers (>300 m from anchor) and computes an
         *    accuracy-and-recency weighted average.
         */
        fun fuseCurrentPosition(samples: List<Position>): Position? {
            if (samples.isEmpty()) return null
            if (samples.size == 1) return samples.first()

            val latestTime = samples.maxOf { it.time ?: 0L }
            val recent = if (latestTime > 0L) {
                samples.filter { latestTime - (it.time ?: 0L) <= RECENT_WINDOW_MS }
            } else {
                samples
            }
            val anchorCandidates = if (latestTime > 0L) {
                recent.filter { latestTime - (it.time ?: 0L) <= ANCHOR_WINDOW_MS }.ifEmpty { recent }
            } else {
                recent
            }
            val anchor = anchorCandidates.minWith(
                compareBy<Position>({ it.accuracy ?: Double.MAX_VALUE }, { -(it.time ?: 0L) })
            )
            val inliers = recent.filter { distanceMeters(anchor.wgs84, it.wgs84) <= OUTLIER_METERS }.ifEmpty { listOf(anchor) }
            if (inliers.size == 1) return inliers.first()

            var weightSum = 0.0
            var latSum = 0.0
            var lngSum = 0.0
            for (sample in inliers) {
                val acc = (sample.accuracy ?: DEFAULT_ACCURACY_METERS).coerceAtLeast(MIN_ACCURACY_METERS)
                val sampleTime = sample.time
                val ageMinutes = if (latestTime > 0L && sampleTime != null) {
                    ((latestTime - sampleTime).coerceAtLeast(0L)) / 60_000.0
                } else {
                    0.0
                }
                val weight = (1.0 / (acc * acc)) * (1.0 / (1.0 + 0.5 * ageMinutes))
                weightSum += weight
                latSum += sample.wgs84.latitude * weight
                lngSum += sample.wgs84.longitude * weight
            }
            val fusedPoint = Point(latSum / weightSum, lngSum / weightSum)
            val bestAccuracy = inliers.mapNotNull { it.accuracy }.minOrNull()
            return Coordinates.position(
                original = fusedPoint,
                system = CoordinateSystem.WGS84,
                accuracy = bestAccuracy,
                time = latestTime.takeIf { it > 0L },
                stale = inliers.all { it.stale }
            )
        }

        private fun distanceMeters(a: Point, b: Point): Double {
            val dLat = Math.toRadians(b.latitude - a.latitude)
            val dLng = Math.toRadians(b.longitude - a.longitude)
            val lat1 = Math.toRadians(a.latitude)
            val lat2 = Math.toRadians(b.latitude)
            val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLng / 2) * sin(dLng / 2)
            return 2.0 * EARTH_RADIUS_METERS * atan2(sqrt(h), sqrt(1.0 - h))
        }
    }
}
