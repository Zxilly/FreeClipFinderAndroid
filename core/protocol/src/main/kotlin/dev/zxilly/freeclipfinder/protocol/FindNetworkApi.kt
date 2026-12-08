package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import io.ktor.http.ContentType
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

class NetworkIdentity(val aaid: String, val deviceId: String, val model: String, val token: String)
class ServerKeys(val version: String, val encryption: ByteArray, val signing: ByteArray, val nonce: ByteArray? = null)
class PairingPreparation(
    val message: ByteArray,
    val timestamp: Long,
    val productId: String,
    val fid: String,
    val displayName: String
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

    suspend fun keys(version: String): ServerKeys {
        val result = post("tag/server_pub_key/list", body(KeyRequest(version)))
        val entries = result.arrayValue().ifEmpty {
            val root = result.objectValue()
            root?.items("list").orEmpty().ifEmpty { listOfNotNull(root?.takeIf { it.containsKey("version") }) }
        }.map { it.objectValue() ?: malformed("server_pub_key/list") }
        val key = entries.maxWithOrNull { left, right -> compareVersions(left.required("version"), right.required("version")) }
            ?: malformed("server_pub_key/list")
        return ServerKeys(
            key.required("version"),
            wireHex(key.required("encPubKey"), "encPubKey", 32),
            wireHex(key.required("signPubKey"), "signPubKey", 65),
            key.text("nonce")?.let { wireHex(it, "nonce", 32) }
        )
    }

    suspend fun prepare(sessionId: String, pubVersion: String, ciphertext: ByteArray): PairingPreparation {
        val result = post("tag/pairing/preparation", body(Preparation(sessionId, pubVersion, ciphertext.toHex())))
            .objectValue() ?: malformed("preparation.result")
        return PairingPreparation(
            wireHex(result.required("pairingMsg"), "pairingMsg"),
            result.text("timestamp")?.toLongOrNull()?.takeIf { it >= 0 } ?: malformed("timestamp"),
            result.required("prodId"),
            result.required("fid"),
            result.text("displayName").orEmpty()
        )
    }

    suspend fun complete(sessionId: String, c5: ByteArray) {
        require(c5.size == PairingCrypto.C5_LEN)
        post("tag/pairing/completion", body(Completion(sessionId, c5.toHex())))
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

    private fun endResult(result: JsonElement?): Long = result.objectValue()?.text("bindTime")?.toLongOrNull()?.takeIf { it > 0 } ?: malformed("bindTime")

    private suspend fun post(endpoint: String, body: JsonObject, allowUnpaired: Boolean = false): JsonElement? {
        val identity = identity()
        if (identity.token.isBlank()) throw ProtocolException("TOKEN_REQUIRED", Problem.TOKEN)
        val headers = Headers.build {
            append(HttpHeaders.ContentType, "application/json; charset=UTF-8")
            append(HttpHeaders.Accept, "application/json")
            append("aaid", identity.aaid)
            append("deviceId", identity.deviceId)
            append("srcTranID", random.hex(16))
            append("timeStamp", (now() / 1_000).toString())
            append("language", "zh-CN")
            append("deviceType", identity.model)
            append("sdkVersion", "61600330")
            append("osVersion", "Android")
            append("version", "6.16.0.330")
            append("FindNetworkVersion", "20211217")
            append(HttpHeaders.Authorization, "Bearer " + identity.token)
        }
        val reply = transport.postJson(base.route(endpoint), headers, body)
        val root = if (reply.status in 200..299) {
            reply.json()
        } else {
            runCatching { wireJson.parseToJsonElement(reply.body).objectValue() }.getOrNull()
                ?.takeIf { it.text("returnCode")?.let { code -> code != "0" } == true }
                ?: throw ProtocolException(reply.status.toString(), Problem.NETWORK)
        }
        val code = root.required("returnCode")
        if (code == "0" || (allowUnpaired && code == "RET_TAG_NOT_PAIRED")) return root["result"]
        val problem = when (code) {
            "40102001001", "40102001002" -> Problem.TOKEN
            "40502001001" -> Problem.ACCESS
            "40402002001" -> Problem.MISSING
            "-1179641480" -> Problem.OWNED
            "50002003001", "50002004001", "40002000001", "40002000002" -> Problem.NETWORK
            else -> Problem.PROTOCOL
        }
        throw ProtocolException(code, problem, responseDescription(root.text("returnDesc"), listOf(identity.token)))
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

    companion object {
        const val BASE = "https://nearby-find-api-drcn.hms.dbankcloud.com/nearby/findnetwork/v1/"
    }
}
