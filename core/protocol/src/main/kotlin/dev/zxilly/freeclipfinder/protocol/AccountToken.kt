package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.WireReply
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import java.io.IOException
import java.security.MessageDigest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val FIND_NETWORK_PACKAGE = "com.huawei.hms.findnetwork"
private const val FIND_NETWORK_CLIENT = "10132067"
private const val ST_PREFIX_LENGTH = 20

// AccountServiceApi.signInByInnerApi: base.profile, country, plus the openid scope silent sign-in always adds.
private const val FIND_NETWORK_SCOPE =
    "openid https://www.huawei.com/auth/account/base.profile https://www.huawei.com/auth/account/country"
private const val DEFAULT_OAUTH_DOMAIN = "oauth-login.platform.dbankcloud.com"
private const val DEFAULT_ACCOUNT_DOMAIN = "hwid-drcn.platform.hicloud.com"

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
    val terminalCategory: String? = null,
    val clientVersion: String = "HwID_",
    val blackScreen: Int = 0,
    val osBrand: String = "ANDROID",
    val deviceBrand: String = ""
)

class SilentTokenRequest(
    val baseSt: String,
    val uuid: String,
    val deviceId: String = uuid,
    val deviceType: String = "6",
    val siteId: String = "1",
    val oauthDomain: String? = null
)

private data class TokenCandidate(val packageName: String, val derive: Boolean)

// lk1.a (UPUtils.getCloudServiceToken): when serviceType == HMS Core package (com.huawei.hwid / com.huawei.hms),
// raw baseSt is sent without SHA-256 derivation. Try raw HMS Core packages first, then derived forms.
private val tokenCandidates = listOf(
    TokenCandidate("com.huawei.hwid", derive = false),
    TokenCandidate("com.huawei.hms", derive = false),
    TokenCandidate(FIND_NETWORK_PACKAGE, derive = true),
    TokenCandidate("com.huawei.hms", derive = true),
    TokenCandidate("com.huawei.hwid", derive = true)
)

fun usableServiceToken(baseSt: String): Boolean = baseSt.length >= ST_PREFIX_LENGTH && baseSt.all { it in '!'..'~' }

fun deriveServiceToken(baseSt: String, serviceType: String): String? {
    if (baseSt.length < ST_PREFIX_LENGTH || serviceType.isEmpty()) return null
    val digest = MessageDigest.getInstance("SHA-256").digest((baseSt + ":" + serviceType).encodeToByteArray())
    return baseSt.substring(0, ST_PREFIX_LENGTH) + digest.toHex()
}

suspend fun silentToken(
    transport: WireTransport,
    baseSt: String,
    uuid: String,
    siteId: String = "1",
    deviceId: String = uuid,
    deviceType: String = "6",
    oauthDomain: String? = null
): AccountAccessToken = silentToken(
    transport,
    SilentTokenRequest(
        baseSt = baseSt,
        uuid = uuid,
        deviceId = deviceId,
        deviceType = deviceType,
        siteId = siteId,
        oauthDomain = oauthDomain
    )
)

suspend fun silentToken(transport: WireTransport, request: SilentTokenRequest): AccountAccessToken {
    if (!usableServiceToken(request.baseSt)) throw ProtocolException("TOKEN_FORMAT", Problem.TOKEN)
    val host = normalizeHuaweiHost(request.oauthDomain) ?: DEFAULT_OAUTH_DOMAIN
    val endpoint = Url("https://$host/oauth2/v3/silent_token?client_id=$FIND_NETWORK_CLIENT&sdkVersion=61300300")
    var rejected: ProtocolException? = null
    for (candidate in tokenCandidates) {
        val token = if (candidate.derive) {
            deriveServiceToken(request.baseSt, candidate.packageName) ?: throw ProtocolException("TOKEN_FORMAT", Problem.TOKEN)
        } else {
            request.baseSt
        }
        try {
            return silentTokenFor(transport, endpoint, request, candidate.packageName, token)
        } catch (error: ProtocolException) {
            // 1101: package/token mismatch. 1202: service token stale or unaccepted for this package form.
            if (!error.code.startsWith("1101") && !error.code.startsWith("1202")) throw error
            rejected = error
        }
    }
    throw rejected ?: ProtocolException("OAUTH_ERROR", Problem.TOKEN)
}

private suspend fun silentTokenFor(
    transport: WireTransport,
    endpoint: Url,
    request: SilentTokenRequest,
    packageName: String,
    serviceToken: String
): AccountAccessToken {
    val reply = accountRequest {
        transport.postForm(
            endpoint,
            Headers.Empty,
            mapOf(
                "grant_type" to "service_token",
                "service_token" to serviceToken,
                "scope" to FIND_NETWORK_SCOPE,
                "device_type" to request.deviceType,
                "package_name" to packageName,
                "siteId" to request.siteId,
                "device_id" to request.deviceId,
                "uuid" to request.uuid,
                "need_code" to "true",
                "app_version" to "6.13.0.320",
                "client_id" to FIND_NETWORK_CLIENT,
                "supportAlg" to "RS256"
            )
        )
    }
    val json = reply.accountJson()
    if ("error" in json) throw oauthFailure(json)
    reply.requireSuccess()
    // SignInSilentHelper.java:288 reads HwIDConstant.ReqTag.expire_in ("expire_in") from /oauth2/v3/silent_token.
    val expires = (json.text("expire_in") ?: json.text("expires_in"))?.toLongOrNull()?.takeIf { it > 0 } ?: malformed("expire_in")
    val accessToken = json.required("access_token").takeIf { it.all { char -> char in '!'..'~' } } ?: malformed("access_token")
    return AccountAccessToken(accessToken, expires, json.text("id_token"), json.text("open_id"), json.text("union_id"), json.text("scope"))
}

/**
 * Matches HMS ServiceTokenAuthRequest (/IdmClientApi/IDM/stAuth):
 * authType=0 (Authorization: currentTimeMillis), isNeedUseSession=false (no Cookie).
 * Note: stAuth validates/extends the serviceToken and returns userID/siteDomain/oauthDomain;
 * it does not necessarily issue a replacement serviceToken string.
 */
suspend fun stAuth(
    transport: WireTransport,
    baseSt: String,
    device: StAuthDevice,
    siteDomain: String? = null,
    random: WireRandom = WireRandom(),
    now: () -> Long = System::currentTimeMillis
): RefreshedServiceToken {
    if (!usableServiceToken(baseSt)) throw ProtocolException("TOKEN_FORMAT", Problem.TOKEN)
    val host = normalizeHuaweiHost(siteDomain) ?: DEFAULT_ACCOUNT_DOMAIN
    val url = Url(
        buildString {
            append("https://").append(host).append("/IdmClientApi/IDM/stAuth")
            append("?Version=69261")
            append("&cVersion=").append(device.clientVersion.encodeWireParameter())
            append("&blackScreen=").append(device.blackScreen)
            append("&appBrand=HUAWEI")
            append("&osBrand=").append(device.osBrand.encodeWireParameter())
            if (device.deviceBrand.isNotEmpty()) append("&deviceBrand=").append(device.deviceBrand.encodeWireParameter())
            append("&ctrID=").append(generateCtrId(now, random))
        }
    )
    val body = buildJsonObject {
        put("version", "69261")
        put("serviceToken", baseSt)
        put("appID", "com.huawei.hms")
        put(
            "deviceInfo",
            buildJsonObject {
                put("deviceID", device.deviceId)
                put("deviceType", device.deviceType)
                put("terminalType", device.terminalType)
                device.wifiSsid?.takeIf(String::isNotEmpty)?.let { put("wifiSSID", it) }
                device.netType?.takeIf(String::isNotEmpty)?.let { put("netType", it) }
                device.terminalCategory?.takeIf(String::isNotEmpty)?.let { put("terminalCategory", it) }
                if (device.uuid.isNotEmpty()) put("uuid", device.uuid)
            }
        )
        put("reqClientType", "7")
        put("loginChannel", "7000000")
        put("deviceSecure", if (device.deviceSecure) "1" else "0")
        put("uuid", device.uuid)
        put("chkAcctChange", "0")
        put("isGetAccount", "0")
        put("isGetAgrVers", 0)
    }
    val headers = Headers.build { append(HttpHeaders.Authorization, now().toString()) }
    val reply = accountRequest { transport.postJson(url, headers, body) }
    val json = reply.accountJson()
    val error = json.text("errorCode")?.toIntOrNull()?.takeIf { it != 0 }
    if (error != null) {
        val description = json.text("errorDesc").orEmpty().replace(baseSt, "").trim()
        val safe = description.take(80).takeIf { it.isNotEmpty() && baseSt !in it && it.none(Char::isISOControl) }
        val problem = if (error == 70002015 || error == 70002016) Problem.REAUTH else Problem.TOKEN
        throw ProtocolException(error.toString(), problem, safe)
    }
    reply.requireSuccess()
    val returnedToken = json.text("serviceToken")?.takeIf(::usableServiceToken)
    return RefreshedServiceToken(
        serviceToken = returnedToken ?: baseSt,
        userId = json.text("userID"),
        siteDomain = normalizeHuaweiHost(json.text("siteDomain")),
        oauthDomain = normalizeHuaweiHost(json.text("oauthDomain"))
    )
}

// Never pass request contents or upstream error descriptions to the UI or exception logger.
private suspend fun accountRequest(block: suspend () -> WireReply<Url>): WireReply<Url> = try {
    block()
} catch (_: IOException) {
    throw ProtocolException("ACCOUNT_TOKEN_IO", Problem.NETWORK)
}

private fun WireReply<Url>.accountJson(): JsonObject = runCatching { wireJson.parseToJsonElement(body) as? JsonObject }.getOrNull()
    ?: requireSuccess().let { malformed("JSON") }

// GwRequestUtils reads error and sub_error as integers. Collapsing those to OAUTH_ERROR hides the only useful code.
private fun oauthFailure(json: JsonObject): ProtocolException {
    val error = json.text("error").gatewayCode()
    val sub = json.text("sub_error").gatewayCode()
    val code = when {
        error == null -> "OAUTH_ERROR"
        error == "invalid_grant" || sub == null -> error
        else -> "$error/$sub"
    }
    val problem = if (error == "server_error" || error == "temporarily_unavailable") Problem.NETWORK else Problem.TOKEN
    return ProtocolException(code, problem)
}

private fun String?.gatewayCode(): String? {
    val value = this ?: return null
    val safe = value.length in 1..40 && value.all { it.isLetterOrDigit() || it == '_' }
    return value.takeIf { safe }
}
