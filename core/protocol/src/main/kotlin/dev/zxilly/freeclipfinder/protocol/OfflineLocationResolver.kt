package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.CoordinateSystem
import dev.zxilly.freeclipfinder.model.LocationResult
import dev.zxilly.freeclipfinder.model.PairingKey
import dev.zxilly.freeclipfinder.model.Point
import dev.zxilly.freeclipfinder.model.Position
import java.util.Locale

/**
 * Resolves Find Network crowdsourced offline locations using local PairingKey material
 * via `findcloud/offline/location/list` + `FNCrypto.decryptTag` (P-224 ECIES + AES-128-GCM).
 */
class OfflineLocationResolver(
    private val network: FindNetworkApi,
    private val crypto: PairingCrypto = PairingCrypto(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend fun locate(keys: List<PairingKey>): LocationResult {
        val now = clock()
        val positions = mutableListOf<Pair<Long, Position>>()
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
                    positions += (time ?: 0L) to position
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

        val sorted = positions.sortedByDescending { it.first }.map { it.second }
        return LocationResult(positions = sorted, battery = latestBattery, stale = sorted.isEmpty())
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
}
