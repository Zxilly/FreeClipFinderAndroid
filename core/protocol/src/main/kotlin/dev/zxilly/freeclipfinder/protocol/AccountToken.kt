package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.WireReply
import io.ktor.http.Headers
import io.ktor.http.Url
import java.io.IOException
import java.security.MessageDigest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val FIND_NETWORK_PACKAGE = "com.huawei.hms.findnetwork"
private const val FIND_NETWORK_CLIENT = "10132067"
private const val ST_PREFIX_LENGTH = 20
private val silentTokenEndpoint = Url("https://oauth-login.platform.dbankcloud.com/oauth2/v3/silent_token?client_id=10132067&sdkVersion=61300300")
private val stAuthEndpoint = Url("https://hwid-drcn.platform.hicloud.com/IdmClientApi/IDM/stAuth")

class AccountAccessToken(
    val accessToken: String,
    val expiresIn: Long,
    val idToken: String?,
    val openId: String?,
    val unionId: String?,
    val scope: String?
)

class RefreshedServiceToken(
    val serviceToken: String,
    val userId: String?,
    val siteDomain: String?,
    val oauthDomain: String?
)

class StAuthDevice(
    val uuid: String,
    val deviceId: String,
    val deviceType: String,
    val terminalType: String,
    val deviceSecure: Boolean,
    val wifiSsid: String? = null,
    val netType: String? = null,
    val terminalCategory: String? = null
)

fun usableServiceToken(baseSt: String): Boolean = baseSt.length >= ST_PREFIX_LENGTH && baseSt.all { it in '!'..'~' }

fun deriveServiceToken(baseSt: String, serviceType: String): String? {
    if (baseSt.length < ST_PREFIX_LENGTH || serviceType.isEmpty()) return null
    val digest = MessageDigest.getInstance("SHA-256").digest((baseSt + ":" + serviceType).encodeToByteArray())
    return baseSt.substring(0, ST_PREFIX_LENGTH) + digest.toHex()
}

suspend fun silentToken(transport: WireTransport, baseSt: String, uuid: String, siteId: String = "1"): AccountAccessToken {
    val derived = deriveServiceToken(baseSt, FIND_NETWORK_PACKAGE) ?: throw ProtocolException("TOKEN_FORMAT", Problem.TOKEN)
    val reply = accountRequest {
        transport.postForm(
            silentTokenEndpoint,
            Headers.Empty,
            mapOf(
                "grant_type" to "service_token",
                "service_token" to derived,
                "scope" to "openid",
                "device_type" to "9",
                "package_name" to FIND_NETWORK_PACKAGE,
                "siteId" to siteId,
                "device_id" to uuid,
                "uuid" to uuid,
                "need_code" to "true",
                "app_version" to "6.13.0.320",
                "client_id" to FIND_NETWORK_CLIENT,
                "supportAlg" to "RS256"
            )
        )
    }
    val json = reply.accountJson()
    if ("error" in json) {
        val code = json.text("error")?.takeIf { it in oauthErrors } ?: "OAUTH_ERROR"
        throw ProtocolException(code, if (code == "server_error" || code == "temporarily_unavailable") Problem.NETWORK else Problem.TOKEN)
    }
    reply.requireSuccess()
    val expires = json.text("expires_in")?.toLongOrNull()?.takeIf { it > 0 } ?: malformed("expires_in")
    val accessToken = json.required("access_token").takeIf { it.all { char -> char in '!'..'~' } } ?: malformed("access_token")
    return AccountAccessToken(accessToken, expires, json.text("id_token"), json.text("open_id"), json.text("union_id"), json.text("scope"))
}

suspend fun stAuth(transport: WireTransport, baseSt: String, device: StAuthDevice): RefreshedServiceToken {
    if (!usableServiceToken(baseSt)) throw ProtocolException("TOKEN_FORMAT", Problem.TOKEN)
    val body = buildJsonObject {
        put("version", 69261)
        put("serviceToken", baseSt)
        put("appID", "com.huawei.hwid")
        put(
            "deviceInfo",
            buildJsonObject {
                put("deviceID", device.deviceId)
                put("deviceType", device.deviceType)
                put("terminalType", device.terminalType)
                device.wifiSsid?.takeIf(String::isNotEmpty)?.let { put("wifiSSID", it) }
                device.netType?.takeIf(String::isNotEmpty)?.let { put("netType", it) }
                device.terminalCategory?.takeIf(String::isNotEmpty)?.let { put("terminalCategory", it) }
            }
        )
        put("reqClientType", "7")
        // HeartbeatSTAuthCase uses AppInfoUtil.HEARTBEATAPPCHANNEL.
        put("loginChannel", "7000001")
        put("deviceSecure", if (device.deviceSecure) "1" else "0")
        put("uuid", device.uuid)
        put("chkAcctChange", "0")
        put("isGetAccount", "0")
        put("isGetAgrVers", 0)
    }
    val reply = accountRequest { transport.postJson(stAuthEndpoint, Headers.Empty, body) }
    val json = reply.accountJson()
    val error = json.text("errorCode")?.toIntOrNull()?.takeIf { it != 0 }
    if (error != null) throw ProtocolException(error.toString(), Problem.TOKEN)
    reply.requireSuccess()
    val serviceToken = json.required("serviceToken").takeIf(::usableServiceToken) ?: malformed("serviceToken")
    return RefreshedServiceToken(serviceToken, json.text("userID"), json.text("siteDomain"), json.text("oauthDomain"))
}

// Never pass request contents or upstream error descriptions to the UI or exception logger.
private suspend fun accountRequest(block: suspend () -> WireReply<Url>): WireReply<Url> = try {
    block()
} catch (_: IOException) {
    throw ProtocolException("ACCOUNT_TOKEN_IO", Problem.NETWORK)
}

private fun WireReply<Url>.accountJson(): JsonObject = runCatching { wireJson.parseToJsonElement(body) as? JsonObject }.getOrNull()
    ?: requireSuccess().let { malformed("JSON") }

private val oauthErrors = setOf(
    "invalid_request", "invalid_client", "invalid_grant", "unauthorized_client", "unsupported_grant_type", "invalid_scope",
    "invalid_token", "access_denied", "server_error", "temporarily_unavailable"
)
