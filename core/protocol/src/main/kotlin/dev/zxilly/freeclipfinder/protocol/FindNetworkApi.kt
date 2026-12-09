package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Device
import dev.zxilly.freeclipfinder.model.DeviceEntry
import dev.zxilly.freeclipfinder.model.DeviceGroup
import dev.zxilly.freeclipfinder.model.LocationResult
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.encodedPath
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

class NetworkIdentity(
    val aaid: String,
    val deviceId: String,
    val model: String,
    val token: String,
    val language: String = "zh",
    val osVersion: String = ""
)

class ServerKeys(val version: String, val encryption: ByteArray, val signing: ByteArray, val nonce: ByteArray? = null)
class PairingPreparation(
    val message: ByteArray,
    val timestamp: Long,
    val productId: String,
    val fid: String,
    val displayName: String
)

class OfflinePubKeyQuery(
    val createTime: String,
    val firstSixByte: String,
    val keyType: Int,
    val pij: Int,
    val pubKeyHash: String
)

class OfflineLocationRecord(
    val offlinePublicKey: String,
    val tag: String,
    val tmpPublicKey: String,
    val encLocation: String,
    val broadcastTime: Long,
    val battery: String?,
    val confidence: Float
)

class FindNetworkApi(
    private val transport: WireTransport,
    private val identity: suspend () -> NetworkIdentity,
    private val base: Url = Url(BASE),
    private val random: WireRandom = WireRandom(),
    private val now: () -> Long = System::currentTimeMillis
) {
    init {
        require(base.encodedPath.endsWith("/"))
    }

    /** Matches FnUserNetworkApi.publicKeyListUserLevel -> tag/findnetworkpubkey/list (data.pubKeys[].qE / qA / version). */
    suspend fun keys(version: String): ServerKeys {
        val data = post("tag/findnetworkpubkey/list", body(KeyRequest(version)))
        val root = data.objectValue()
        val entries = data.arrayValue().ifEmpty {
            root?.items("pubKeys").orEmpty()
                .ifEmpty { root?.items("list").orEmpty() }
                .ifEmpty { listOfNotNull(root?.takeIf { it.containsKey("version") }) }
        }.map { it.objectValue() ?: malformed("findnetworkpubkey/list") }
        val key = entries.maxWithOrNull { left, right -> compareVersions(left.required("version"), right.required("version")) }
            ?: malformed("findnetworkpubkey/list")
        val encHex = key.text("qE")?.takeIf(String::isNotBlank) ?: key.required("encPubKey")
        val signHex = key.text("qA")?.takeIf(String::isNotBlank) ?: key.required("signPubKey")
        return ServerKeys(
            key.required("version"),
            wireHex(encHex, "qE", 32),
            wireHex(signHex, "qA", 65),
            key.text("nonce")?.let { wireHex(it, "nonce", 32) }
        )
    }

    /** Matches FnUserNetworkApi.pairReady -> tag/pairing/preparation (PairReadyResult: pairingMsg, pairingTime, prodId, fid, displayName). */
    suspend fun prepare(sessionId: String, pubVersion: String, ciphertext: ByteArray): PairingPreparation {
        val data = post("tag/pairing/preparation", body(Preparation(sessionId, pubVersion, ciphertext.toUpperHex())))
            .objectValue() ?: malformed("preparation.data")
        val timeText = data.text("pairingTime") ?: data.text("timestamp")
        val parsedTime = if (timeText == null) {
            0L
        } else {
            timeText.toLongOrNull()?.takeIf { it >= 0 } ?: malformed("pairingTime")
        }
        return PairingPreparation(
            wireHex(data.required("pairingMsg"), "pairingMsg"),
            parsedTime,
            data.required("prodId"),
            data.required("fid"),
            data.text("displayName").orEmpty()
        )
    }

    suspend fun complete(sessionId: String, c5: ByteArray) {
        require(c5.size == PairingCrypto.C5_LEN)
        post("tag/pairing/completion", body(Completion(sessionId, c5.toUpperHex())))
    }

    suspend fun end(sessionId: String, bindTime: Long): Long {
        val payload = body(End(sessionId, bindTime, 0))
        return try {
            endResult(post("tag/pairing/end", payload))
        } catch (error: Exception) {
            if (error is CancellationException || (error !is IOException && error !is ProtocolException)) throw error
            endResult(post("tag/pairing/end", payload))
        }
    }

    suspend fun closePairing(sessionId: String, bindTime: Long, cancelled: Boolean) {
        post("tag/pairing/end", body(End(sessionId, bindTime, if (cancelled) 1 else 2)))
    }

    suspend fun unpair(fid: String) {
        post("tag/unpairing", body(Unpair(fid)), allowUnpaired = true)
    }

    suspend fun devices(): JsonElement? = post("tag/user/devlist", buildJsonObject {})
    suspend fun serialNumbers(): JsonElement? = post("devicesync/user/snlist", buildJsonObject {})

    /** Matches FnUserNetworkApi.queryOfflineLocation -> findcloud/offline/location/list. */
    suspend fun offlineLocations(fid: String, pubKeys: List<OfflinePubKeyQuery>): List<OfflineLocationRecord> {
        if (pubKeys.isEmpty()) return emptyList()
        val data = post(
            "findcloud/offline/location/list",
            body(
                OfflineLocationRequest(
                    fid = fid,
                    offlinePubKeyList = pubKeys.map {
                        OfflinePubKeyPayload(
                            createTime = it.createTime,
                            firstSixByte = it.firstSixByte,
                            keyType = it.keyType,
                            pij = it.pij,
                            pubKeyHash = it.pubKeyHash
                        )
                    }
                )
            )
        )
        val root = data.objectValue()
        val entries = root?.items("offlineLocateInfoList").orEmpty().ifEmpty { data.arrayValue() }
        return entries.mapNotNull { item ->
            val obj = item.objectValue() ?: return@mapNotNull null
            val keyHash = obj.text("offlinePublicKey")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val tag = obj.text("tag")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val tmpKey = obj.text("tmpPublickey")?.takeIf(String::isNotBlank)
                ?: obj.text("tmpPublicKey")?.takeIf(String::isNotBlank)
                ?: return@mapNotNull null
            val enc = obj.text("encLocation")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            OfflineLocationRecord(
                offlinePublicKey = keyHash,
                tag = tag,
                tmpPublicKey = tmpKey,
                encLocation = enc,
                broadcastTime = obj.text("broadcastTime")?.toLongOrNull() ?: obj.text("createTime")?.toLongOrNull() ?: 0L,
                battery = obj.text("battery"),
                confidence = obj.text("confidence")?.toFloatOrNull() ?: 0f
            )
        }
    }

    /** Parses DevListResponse (data.devList[] + data.relationList[]) into UI DeviceEntry records. */
    suspend fun userDevices(): List<DeviceEntry> {
        val data = devices().objectValue() ?: return emptyList()
        val relations = data.items("relationList").mapNotNull { it.objectValue() }
        val relationsBySn = relations.associateBy { it.text("deviceSn").orEmpty() }
        val relationsByFid = relations.associateBy { it.text("deviceFid").orEmpty() }
        val grouped = LinkedHashMap<String, DeviceEntry>()
        for (item in data.items("devList")) {
            val dev = item.objectValue() ?: continue
            val basic = dev.obj("devBasicInfo")
            val rawSn = dev.text("sn")?.takeIf(String::isNotBlank) ?: basic?.text("sn").orEmpty()
            if (rawSn.isBlank()) continue
            val relation = relationsByFid[rawSn] ?: relationsBySn[rawSn]
            val primarySn = relation?.text("deviceSn")?.takeIf(String::isNotBlank) ?: rawSn
            val id = relation?.text("deviceFid")?.takeIf(String::isNotBlank) ?: primarySn
            val model = dev.text("prodId")?.takeIf(String::isNotBlank) ?: basic?.text("productId").orEmpty()
            val bindTime = dev.text("bindTime")?.toLongOrNull()?.takeIf { it > 0L }
            val groupKey = when {
                relation != null -> primarySn
                bindTime != null && model.isNotBlank() -> "$model:$bindTime"
                else -> primarySn
            }
            val name = basic?.text("tagName")?.takeIf(String::isNotBlank)
                ?: basic?.text("deviceName")?.takeIf(String::isNotBlank)
                ?: friendlyModelName(model)
            val firmware = dev.text("firmwareVersion")?.takeIf(String::isNotBlank) ?: basic?.text("firmwareVersion").orEmpty()
            val battery = basic?.text("batteryLevel")?.toIntOrNull()?.takeIf { it in 0..100 }
            val deviceType = basic?.text("deviceType").orEmpty()
            val existing = grouped[groupKey]
            if (existing == null || (relation != null && rawSn == primarySn)) {
                grouped[groupKey] = DeviceEntry(
                    Device(
                        id = id,
                        name = name.ifBlank { existing?.device?.name.orEmpty() },
                        model = model.ifBlank { existing?.device?.model.orEmpty() },
                        typeName = basic?.text("goodsType").orEmpty().ifBlank { existing?.device?.typeName.orEmpty() },
                        firmware = firmware.ifBlank { existing?.device?.firmware.orEmpty() },
                        sn = primarySn,
                        type = deviceType.toIntOrNull() ?: existing?.device?.type ?: 0,
                        peripheralType = deviceType.ifBlank { existing?.device?.peripheralType.orEmpty() },
                        capabilities = emptyList(),
                        locateResult = LocationResult(battery = battery ?: existing?.device?.locateResult?.battery)
                    ),
                    DeviceGroup.TAG
                )
            }
        }
        return grouped.values.toList()
    }

    private fun endResult(data: JsonElement?): Long = data.objectValue()?.text("bindTime")?.toLongOrNull()?.takeIf { it > 0 } ?: malformed("bindTime")

    /** Matches HttpHeader.getUserCommonHeaders + FindNetworkCloudResponse (retCode / retMsg / data). */
    private suspend fun post(endpoint: String, body: JsonObject, allowUnpaired: Boolean = false): JsonElement? {
        val identity = identity()
        if (identity.token.isBlank()) throw ProtocolException("TOKEN_REQUIRED", Problem.TOKEN)
        val phoneModel = identity.model.let { if (it.length > 10) it.takeLast(10).trim() else it }
        val headers = Headers.build {
            append(HttpHeaders.ContentType, "application/json; charset=UTF-8")
            append(HttpHeaders.Accept, "application/json")
            append("aaid", identity.aaid)
            append("deviceId", identity.deviceId)
            append("srcTranID", random.hex(16))
            append("version", "6.16.0.330")
            append("timeStamp", (now() / 1_000).toString())
            append("language", identity.language)
            append("deviceType", phoneModel)
            append("sdkVersion", "61600330")
            append("osVersion", identity.osVersion)
            append(HttpHeaders.Authorization, "Bearer " + identity.token)
        }
        val reply = transport.postJson(base.route(endpoint), headers, body)
        val root = if (reply.status in 200..299) {
            reply.json()
        } else {
            runCatching { wireJson.parseToJsonElement(reply.body).objectValue() }.getOrNull()
                ?.takeIf { (it.text("retCode") ?: it.text("returnCode"))?.let { code -> code != "0" } == true }
                ?: throw ProtocolException(reply.status.toString(), Problem.NETWORK)
        }
        val code = root.text("retCode")?.takeIf(String::isNotBlank) ?: root.required("returnCode")
        if (code == "0" || (allowUnpaired && (code == RET_TAG_NOT_PAIRED || code == "RET_TAG_NOT_PAIRED"))) {
            return root["data"] ?: root["result"]
        }
        val problem = when (code) {
            "40102001001", "40102001002" -> Problem.TOKEN
            "40502001001" -> Problem.ACCESS
            "40402002001" -> Problem.MISSING
            "40302002001", "-1179641480" -> Problem.OWNED
            "50002003001", "50002004001" -> Problem.NETWORK
            else -> Problem.PROTOCOL
        }
        val msg = root.text("retMsg") ?: root.text("returnDesc")
        throw ProtocolException(code, problem, responseDescription(msg, listOf(identity.token)))
    }

    private inline fun <reified T> body(value: T) = wireJson.encodeToJsonElement(value).jsonObject

    private fun compareVersions(left: String, right: String): Int {
        val a = left.split('.')
        val b = right.split('.')
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { "0" }
            val y = b.getOrElse(i) { "0" }
            val comparison = if (x.toLongOrNull() != null && y.toLongOrNull() != null) x.toLong().compareTo(y.toLong()) else x.compareTo(y)
            if (comparison != 0) return comparison
        }
        return 0
    }

    @Serializable private class KeyRequest(@SerialName("version") val version: String)

    @Serializable private class Preparation(
        @SerialName("sessionId") val sessionId: String,
        @SerialName("pubVersion") val pubVersion: String,
        @SerialName("pairingMsg") val pairingMsg: String
    )

    @Serializable private class Completion(@SerialName("sessionId") val sessionId: String, @SerialName("pairingMsg") val pairingMsg: String)

    @Serializable private class End(@SerialName("sessionId") val sessionId: String, @SerialName("bindTime") val bindTime: Long, @SerialName("event") val event: Int)

    @Serializable private class Unpair(@SerialName("sn") val fid: String)

    @Serializable private class OfflineLocationRequest(
        @SerialName("fid") val fid: String,
        @SerialName("offlinePubKeyList") val offlinePubKeyList: List<OfflinePubKeyPayload>
    )

    @Serializable private class OfflinePubKeyPayload(
        @SerialName("createTime") val createTime: String,
        @SerialName("firstSixByte") val firstSixByte: String,
        @SerialName("keyType") val keyType: Int,
        @SerialName("pij") val pij: Int,
        @SerialName("pubKeyHash") val pubKeyHash: String
    )

    companion object {
        const val BASE = "https://nearby-find-api-drcn.hms.dbankcloud.com/nearby/findnetwork/v1/"
        const val RET_TAG_NOT_PAIRED = "40302002010"

        fun friendlyModelName(productId: String): String = when (productId.uppercase()) {
            "ZAAS" -> "HUAWEI FreeClip 2"
            else -> ""
        }
    }
}
