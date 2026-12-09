package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import java.io.IOException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Values already resolved by the same Android calls LoginRequest and HttpRequest use. */
class AccountLoginFacts(
    val account: String,
    val accountType: String,
    val terminalType: String,
    val osVersion: String,
    val plmn: String,
    val language: String,
    val deviceId: String,
    val deviceType: String,
    val deviceAlias: String,
    val terminalCategory: String,
    val netType: String,
    val wifiSsid: String,
    val uuid: String,
    val deviceSecure: Boolean,
    val talkback: Int,
    val clientVersion: String,
    val blackScreen: Int,
    val osBrand: String,
    val deviceBrand: String
)

data class AccountSiteOption(
    val siteId: Int,
    val countryCode: String = "",
    val regCountryCode: String = "",
    val nickName: String = "",
    val loginId: String = "",
    val siteDomain: String = "",
    val oauthDomain: String = "",
    val homeZone: Int = 0
)

data class VerificationChannel(
    val name: String,
    val accountType: String,
    val sent: Boolean = false
) {
    val isPhone: Boolean get() = accountType == "2" || accountType == "6"
    val isEmail: Boolean get() = accountType == "1" || accountType == "5"
    val isSupported: Boolean get() = (isPhone || isEmail) && name.isNotBlank()
}

data class AccountLogin(
    val serviceToken: String,
    val userId: String,
    val siteId: String = "1",
    val siteDomain: String = DEFAULT_ACCOUNT_HOST,
    val oauthDomain: String = DEFAULT_OAUTH_HOST,
    val homeZone: Int = 0
)

sealed interface AccountLoginOutcome {
    data class SignedIn(val login: AccountLogin) : AccountLoginOutcome
    data class ChooseAccount(val options: List<AccountSiteOption>) : AccountLoginOutcome
    data class VerificationRequired(
        val selected: VerificationChannel,
        val channels: List<VerificationChannel>,
        val riskFlag: String = "",
        val detail: String? = null
    ) : AccountLoginOutcome
}

/**
 * Path-agnostic session cookie jar matching HMS HwIDCookieManager + UPHttpRequest.saveCookie/headerPutCookie.
 * HMS extracts `name=value` ignoring Path/Domain so risk cookies from `/IdmClientApi/IDM/loginV3` are sent to
 * both `/IdmClientApi/IDM/getSMSCodeV3Authed` and `/AccountServer/IUserInfoMng/getEMailCodeAfterAuth`.
 */
class AccountSessionCookies {
    private val cookies = LinkedHashMap<String, String>()

    fun absorb(setCookies: List<String>) {
        for (raw in setCookies) {
            val pair = raw.substringBefore(';').trim()
            val sep = pair.indexOf('=')
            if (sep <= 0) continue
            val name = pair.substring(0, sep).trim()
            val value = pair.substring(sep + 1).trim()
            if (name.isNotEmpty()) cookies[name] = value
        }
    }

    fun headerValue(): String? = if (cookies.isEmpty()) {
        null
    } else {
        cookies.entries.joinToString("; ") { (name, value) -> "$name=$value" }
    }

    fun size(): Int = cookies.size

    fun clear() = cookies.clear()
}

/**
 * Stateful HMS Account Kit loginV3 flow matching:
 * GetResourceRequest (upLogin503) -> GetUserSiteIdRequest (t40) -> SetTransferKeyRequest ->
 * LoginRequest (jm0 / loginV3) -> optional GetSMSCodeV3Request (c40 / getSMSCodeV3Authed) or
 * GetEmailAuthCodeRequest (z20 / getEMailCodeAfterAuth) -> LoginRequest resubmit.
 */
class AccountLoginFlow(
    private val defaultBaseUrl: String = DEFAULT_ACCOUNT_BASE,
    private val random: WireRandom = WireRandom(),
    private val now: () -> Long = System::currentTimeMillis
) {
    private val cookies = AccountSessionCookies()
    private var cachedPublicKey: String? = null
    private var activeFacts: AccountLoginFacts? = null
    private var activeSiteHost: String = defaultBaseUrl.trimEnd('/')
    private var activeSiteId: Int = 1
    private var activeOauthHost: String = DEFAULT_OAUTH_HOST
    private var activeHomeZone: Int = 0
    private var activeUserAccount: String = ""
    private var activeAccountType: String = ""
    private var activeAnonymousLoginId: String = ""
    private var verificationChannels: List<VerificationChannel> = emptyList()
    private var selectedVerification: VerificationChannel? = null

    fun reset() {
        cookies.clear()
        cachedPublicKey = null
        activeFacts = null
        activeSiteHost = defaultBaseUrl.trimEnd('/')
        activeSiteId = 1
        activeOauthHost = DEFAULT_OAUTH_HOST
        activeHomeZone = 0
        activeUserAccount = ""
        activeAccountType = ""
        activeAnonymousLoginId = ""
        verificationChannels = emptyList()
        selectedVerification = null
    }

    suspend fun login(
        transport: WireTransport,
        password: String,
        facts: AccountLoginFacts,
        selectedOption: AccountSiteOption? = null
    ): AccountLoginOutcome {
        val rawAccount = facts.account.trim()
        if (rawAccount.isEmpty() || password.isEmpty()) throw ProtocolException("LOGIN_INPUT", Problem.ACCOUNT)

        val formattedAccount = normalizeInitialAccount(rawAccount, facts.accountType)
        activeFacts = facts
        activeAccountType = facts.accountType
        activeUserAccount = formattedAccount
        activeAnonymousLoginId = selectedOption?.loginId.orEmpty()
        verificationChannels = emptyList()
        selectedVerification = null
        if (selectedOption == null) cookies.clear()

        val publicKey = ensurePublicKey(transport, defaultBaseUrl.trimEnd('/'), facts)

        val resolvedOption = if (selectedOption != null) {
            selectedOption
        } else {
            val lookup = lookupUserSite(transport, defaultBaseUrl.trimEnd('/'), rawAccount, formattedAccount, facts)
            when {
                lookup.options.size > 1 -> return AccountLoginOutcome.ChooseAccount(lookup.options)
                lookup.options.size == 1 -> lookup.options.first()
                lookup.existAccountFlag == "0" -> throw ProtocolException("70002001", Problem.ACCOUNT)
                else -> AccountSiteOption(siteId = lookup.siteId.takeIf { it > 0 } ?: 1)
            }
        }

        applySiteOption(resolvedOption, formattedAccount, facts.accountType)
        if (selectedOption != null && resolvedOption.loginId.isNotEmpty()) {
            activeAnonymousLoginId = resolvedOption.loginId
        }

        return executeLoginV3(transport, password, publicKey, verificationCode = "", verificationChannel = null)
    }

    suspend fun verify(
        transport: WireTransport,
        password: String,
        code: String,
        channel: VerificationChannel? = null
    ): AccountLoginOutcome {
        val facts = activeFacts ?: throw ProtocolException("LOGIN_SESSION_EXPIRED", Problem.LOGIN)
        val trimmedCode = code.trim()
        if (trimmedCode.isEmpty()) throw ProtocolException("LOGIN_INPUT", Problem.VERIFICATION)
        val target = channel ?: selectedVerification ?: throw ProtocolException("LOGIN_SESSION_EXPIRED", Problem.LOGIN)
        selectedVerification = target
        val publicKey = ensurePublicKey(transport, activeSiteHost, facts)
        return executeLoginV3(transport, password, publicKey, verificationCode = trimmedCode, verificationChannel = target)
    }

    suspend fun resendVerificationCode(
        transport: WireTransport,
        channel: VerificationChannel? = null
    ): VerificationChannel {
        val facts = activeFacts ?: throw ProtocolException("LOGIN_SESSION_EXPIRED", Problem.LOGIN)
        val target = channel ?: selectedVerification ?: verificationChannels.firstOrNull()
            ?: throw ProtocolException("LOGIN_SESSION_EXPIRED", Problem.LOGIN)
        sendVerificationCode(transport, facts, target)
        val updated = target.copy(sent = true)
        selectedVerification = updated
        verificationChannels = verificationChannels.map {
            if (it.name == updated.name && it.accountType == updated.accountType) updated else it
        }
        return updated
    }

    private fun applySiteOption(option: AccountSiteOption, formattedAccount: String, accountType: String) {
        activeSiteId = option.siteId.takeIf { it > 0 } ?: 1
        activeSiteHost = normalizeHuaweiBaseUrl(option.siteDomain) ?: defaultBaseUrl.trimEnd('/')
        activeOauthHost = normalizeHuaweiHost(option.oauthDomain) ?: DEFAULT_OAUTH_HOST
        activeHomeZone = option.homeZone
        activeUserAccount = applyCountryPrefix(formattedAccount, accountType, option.countryCode)
    }

    private suspend fun ensurePublicKey(transport: WireTransport, baseUrl: String, facts: AccountLoginFacts): String {
        cachedPublicKey?.let { return it }
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            append("<GetResourceReq>")
            append("<version>69261</version>")
            append("<resourceID>upLogin503</resourceID>")
            append("<languageCode>").append(xmlText(facts.language)).append("</languageCode>")
            append("<reqClientType>0</reqClientType>")
            append("</GetResourceReq>")
        }
        // GetResourceRequest inherits authType=1 (no Authorization when logged out) and isNeedUseSession=true.
        val reply = accountCall {
            transport.postText(
                Url("$baseUrl/AccountServer/IUserInfoMng/getResource${query(facts)}"),
                accountHeaders(useAuthTimestamp = false, useSession = true),
                "text/html; charset=UTF-8",
                xml
            )
        }.requireSuccess()
        val content = Regex("<ResourceContent>([\\s\\S]*?)</ResourceContent>").find(reply.body)?.groupValues?.get(1)
            ?: malformed("public-key")
        val decoded = content.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
        val key = (runCatching { wireJson.parseToJsonElement(decoded) as? JsonObject }.getOrNull())?.text("public-key")
        val valid = key?.takeIf { it.length >= 64 && it.all { ch -> ch in '0'..'9' || ch in 'A'..'F' || ch in 'a'..'f' } }
            ?: malformed("public-key")
        cachedPublicKey = valid
        return valid
    }

    private suspend fun lookupUserSite(
        transport: WireTransport,
        baseUrl: String,
        rawAccount: String,
        formattedAccount: String,
        facts: AccountLoginFacts
    ): SiteLookupResult {
        val body = buildJsonObject {
            put("version", "69261")
            if (facts.accountType == "2" && !formattedAccount.matches(PHONE_00_REGEX) && !formattedAccount.startsWith("+")) {
                put("phoneDigest", sha512AccountDigest(formattedAccount))
                if (rawAccount.isNotEmpty() && !rawAccount.equals(formattedAccount, ignoreCase = true)) {
                    put("phoneDigest2", sha512AccountDigest(rawAccount))
                }
            } else {
                put("accountDigest", sha512AccountDigest(formattedAccount.lowercase(Locale.ENGLISH)))
                if (rawAccount.isNotEmpty() && !rawAccount.equals(formattedAccount, ignoreCase = true)) {
                    put("accountDigest2", sha512AccountDigest(rawAccount.lowercase(Locale.ENGLISH)))
                }
            }
            put("sceneID", "1")
            put("accountType", facts.accountType)
            put("languageCode", facts.language)
        }
        // GetUserSiteIdRequest (t40): authType=1 (no Authorization when logged out), isNeedUseSession=true.
        val reply = accountCall {
            transport.postJson(
                Url("$baseUrl/IdmClientApi/IDM/getUserSiteIdForLogin${query(facts)}"),
                accountHeaders(useAuthTimestamp = false, useSession = true),
                body
            )
        }
        val json = runCatching { wireJson.parseToJsonElement(reply.body) as? JsonObject }.getOrNull()
            ?: reply.requireSuccess().let { malformed("getUserSiteIdForLogin") }
        val error = json.text("errorCode")?.toIntOrNull()?.takeIf { it != 0 }
        if (error != null || reply.status !in 200..299) {
            throw mapAccountError(error, reply.status, json.text("errorDesc"), listOf(rawAccount, formattedAccount))
        }
        val siteId = json.text("siteID")?.toIntOrNull() ?: 1
        val existFlag = json.text("existAccountFlag").orEmpty()
        val options = json.items("siteInfoList").mapNotNull { item ->
            val obj = item.objectValue() ?: return@mapNotNull null
            AccountSiteOption(
                siteId = obj.text("siteID")?.toIntOrNull() ?: siteId,
                countryCode = obj.text("cy").orEmpty(),
                regCountryCode = obj.text("rCY").orEmpty(),
                nickName = obj.text("nickName").orEmpty(),
                loginId = obj.text("loginID").orEmpty(),
                siteDomain = obj.text("siteDomain")?.trim().orEmpty(),
                oauthDomain = obj.text("oauthDomain")?.trim().orEmpty(),
                homeZone = obj.text("homeZone")?.toIntOrNull() ?: 0
            )
        }
        return SiteLookupResult(siteId, existFlag, options)
    }

    private suspend fun requestTransferKey(
        transport: WireTransport,
        baseUrl: String,
        facts: AccountLoginFacts,
        publicKey: String
    ): TransferKey? {
        if (activeSiteId != 1) return null
        return runCatching {
            val tmpKey = random.bytes(16).toUpperHex()
            val transferKeyId = "D-" + random.bytes(16).toUpperHex()
            val encryptedTmpKey = rsaEncryptUpperHex(tmpKey, publicKey)
            val body = buildJsonObject {
                put("version", "69261")
                put("transferKey", encryptedTmpKey)
                put("languageCode", facts.language)
                put("clientType", "1")
                put("transferKeyID", transferKeyId)
                put("sceneID", 1)
            }
            // SetTransferKeyRequest: authType=1 (no Authorization when logged out), isNeedUseSession=false.
            val reply = transport.postJson(
                Url("$baseUrl/IdmClientApi/v2/setTransferKey${query(facts)}"),
                accountHeaders(useAuthTimestamp = false, useSession = false),
                body
            )
            if (reply.status !in 200..299) return@runCatching null
            val json = wireJson.parseToJsonElement(reply.body) as? JsonObject ?: return@runCatching null
            val error = json.text("errorCode")?.toIntOrNull()?.takeIf { it != 0 }
            if (error != null) return@runCatching null
            val serverKeyId = json.text("transferKeyID")?.takeIf(String::isNotBlank) ?: return@runCatching null
            val encryptedServerKey = json.text("transferKey")?.takeIf(String::isNotBlank) ?: return@runCatching null
            val serverKey = hwIdAesGcmDecrypt(encryptedServerKey, tmpKey)
            if (serverKey.length < 32 || serverKey == encryptedServerKey) return@runCatching null
            TransferKey(serverKeyId, serverKey)
        }.getOrNull()
    }

    private suspend fun executeLoginV3(
        transport: WireTransport,
        password: String,
        publicKey: String,
        verificationCode: String,
        verificationChannel: VerificationChannel?
    ): AccountLoginOutcome {
        val facts = activeFacts ?: throw ProtocolException("LOGIN_SESSION_EXPIRED", Problem.LOGIN)
        val transferKey = requestTransferKey(transport, activeSiteHost, facts, publicKey)
        fun encryptReq(value: String): String = if (transferKey != null && value.isNotEmpty()) hwIdAesGcmEncrypt(value, transferKey.key, random) else value

        fun decryptResp(value: String): String = if (transferKey != null && value.isNotEmpty()) hwIdAesGcmDecrypt(value, transferKey.key) else value

        val body = buildJsonObject {
            put("version", "69261")
            if (transferKey != null) put("transferKeyID", transferKey.id)
            put("accountType", activeAccountType)
            put("userAccount", encryptReq(activeUserAccount))
            put(
                "password",
                if (transferKey != null) {
                    hwIdAesGcmEncrypt(password, transferKey.key, random)
                } else {
                    rsaEncryptUpperHex(password, publicKey)
                }
            )
            put("terminalType", facts.terminalType)
            put("reqClientType", "7")
            put("loginChannel", "7000000")
            put("osVersion", facts.osVersion)
            put("plmn", facts.plmn)
            put("appID", "com.huawei.hms")
            if (facts.deviceAlias.isNotEmpty()) put("deviceAliasName", facts.deviceAlias)
            if (facts.uuid.isNotEmpty()) put("uuid", encryptReq(facts.uuid))
            put("languageCode", facts.language)
            put("clientID", "")
            if (activeAnonymousLoginId.isNotEmpty()) put("anonymousLoginID", activeAnonymousLoginId)
            putJsonObject("deviceInfo") {
                put("deviceID", encryptReq(facts.deviceId))
                put("deviceType", facts.deviceType)
                put("terminalType", facts.terminalType)
                if (facts.wifiSsid.isNotEmpty()) put("wifiSSID", facts.wifiSsid)
                if (facts.netType.isNotEmpty()) put("netType", facts.netType)
                if (facts.deviceAlias.isNotEmpty()) put("deviceAliasName", facts.deviceAlias)
                if (facts.terminalCategory.isNotEmpty()) put("terminalCategory", facts.terminalCategory)
                if (facts.uuid.isNotEmpty()) put("uuid", encryptReq(facts.uuid))
            }
            put("talkback", facts.talkback)
            put("deviceSecure", if (facts.deviceSecure) "1" else "0")
            put("mainAcctLogin", "1")
            put("tcisFlag", "0")
            put("riskToken", "")
            if (verificationCode.isNotEmpty() && verificationChannel != null) {
                put("twoStepVerifyCode", encryptReq(verificationCode))
                put("verifyAccountType", verificationChannel.accountType)
                put("verifyUserAccount", encryptReq(verificationChannel.name))
            }
        }
        // LoginRequest (jm0): authType=0 (Authorization: currentTimeMillis), isNeedUseSession=true, isNeedSaveSession=true.
        val reply = accountCall {
            transport.postJson(
                Url("$activeSiteHost/IdmClientApi/IDM/loginV3${query(facts)}"),
                accountHeaders(useAuthTimestamp = true, useSession = true),
                body
            )
        }
        // IdmClientHttpRequest saves Set-Cookie even on HTTP 500 JSON responses when errorCode != 0.
        cookies.absorb(reply.setCookies)

        val json = runCatching { wireJson.parseToJsonElement(reply.body) as? JsonObject }.getOrNull()
            ?: reply.requireSuccess().let { malformed("loginV3") }
        val error = json.text("errorCode")?.toIntOrNull()?.takeIf { it != 0 }
        val secrets = listOf(password, facts.account, activeUserAccount, verificationCode)
        if (error == 70002080 && verificationCode.isEmpty()) {
            return handleVerificationChallenge(transport, facts, json.text("errorDesc"), secrets)
        }
        if (error != null || reply.status !in 200..299) {
            if (error == 70008804 || error == 70001101) {
                verificationChannels = emptyList()
                selectedVerification = null
            }
            throw mapAccountError(error, reply.status, json.text("errorDesc"), secrets)
        }

        val rawToken = json.required("serviceToken")
        val token = decryptResp(rawToken).takeIf(::usableServiceToken) ?: malformed("serviceToken")
        val userId = json.text("userID")?.takeIf(String::isNotBlank) ?: malformed("userID")
        val resolvedSiteDomain = normalizeHuaweiHost(json.text("siteDomain"))
            ?: normalizeHuaweiHost(activeSiteHost)
            ?: DEFAULT_ACCOUNT_HOST
        val resolvedOauthDomain = normalizeHuaweiHost(json.text("oauthDomain")) ?: activeOauthHost
        val resolvedHomeZone = json.text("homeZone")?.toIntOrNull() ?: activeHomeZone
        return AccountLoginOutcome.SignedIn(
            AccountLogin(
                serviceToken = token,
                userId = userId,
                siteId = activeSiteId.toString(),
                siteDomain = resolvedSiteDomain,
                oauthDomain = resolvedOauthDomain,
                homeZone = resolvedHomeZone
            )
        )
    }

    private suspend fun handleVerificationChallenge(
        transport: WireTransport,
        facts: AccountLoginFacts,
        rawErrorDesc: String?,
        secrets: List<String>
    ): AccountLoginOutcome.VerificationRequired {
        val parsed = parseVerificationChallenge(rawErrorDesc)
        val supported = parsed.channels.filter { it.isSupported }
        val channels = when {
            supported.isNotEmpty() -> supported

            parsed.channels.isNotEmpty() -> {
                // Server only offered non-SMS/non-email channels (e.g. trusted device push -1/-2).
                throw ProtocolException(
                    "70002080_NO_CHANNEL",
                    Problem.VERIFICATION,
                    responseDescription(rawErrorDesc, secrets)
                )
            }

            else -> listOf(VerificationChannel(activeUserAccount, activeAccountType, sent = false))
        }
        val preferred = channels.firstOrNull { it.sent }
            ?: channels.firstOrNull { it.accountType == "2" }
            ?: channels.firstOrNull { it.accountType == "6" }
            ?: channels.first()

        val active = if (!preferred.sent) {
            sendVerificationCode(transport, facts, preferred)
            preferred.copy(sent = true)
        } else {
            preferred
        }
        verificationChannels = channels.map {
            if (it.name == active.name && it.accountType == active.accountType) active else it
        }
        selectedVerification = active
        return AccountLoginOutcome.VerificationRequired(
            selected = active,
            channels = verificationChannels,
            riskFlag = parsed.riskFlag,
            detail = active.name
        )
    }

    private suspend fun sendVerificationCode(
        transport: WireTransport,
        facts: AccountLoginFacts,
        channel: VerificationChannel
    ) {
        if (channel.isEmail) {
            sendEmailVerificationCode(transport, facts, channel)
        } else {
            sendSmsVerificationCode(transport, facts, channel)
        }
    }

    /** Matches GetSMSCodeV3Request (c40): sceneID="1" -> /IdmClientApi/IDM/getSMSCodeV3Authed, isNeedEncrypt=false. */
    private suspend fun sendSmsVerificationCode(
        transport: WireTransport,
        facts: AccountLoginFacts,
        channel: VerificationChannel
    ) {
        val mobilePhone = formatPhoneTo00(channel.name)
        val body = buildJsonObject {
            put("version", "69261")
            put("accountType", activeAccountType)
            put("userAccount", activeUserAccount)
            put("languageCode", facts.language)
            put("reqClientType", "7")
            put("loginChannel", "7000000")
            put("sceneID", "1")
            put("mobilePhone", mobilePhone)
            putJsonObject("deviceInfo") {
                put("deviceID", facts.deviceId)
                put("deviceType", facts.deviceType)
                put("terminalType", facts.terminalType)
                if (facts.wifiSsid.isNotEmpty()) put("wifiSSID", facts.wifiSsid)
                if (facts.netType.isNotEmpty()) put("netType", facts.netType)
                if (facts.deviceAlias.isNotEmpty()) put("deviceAliasName", facts.deviceAlias)
                if (facts.terminalCategory.isNotEmpty()) put("terminalCategory", facts.terminalCategory)
                if (facts.uuid.isNotEmpty()) put("uuid", facts.uuid)
            }
            put("plmn", facts.plmn)
            put("talkback", facts.talkback.toString())
        }
        // c40: authType=1 (no Authorization when logged out), isNeedUseSession=true, isNeedSaveSession=true.
        val reply = accountCall {
            transport.postJson(
                Url("$activeSiteHost/IdmClientApi/IDM/getSMSCodeV3Authed${query(facts)}"),
                accountHeaders(useAuthTimestamp = false, useSession = true),
                body
            )
        }
        cookies.absorb(reply.setCookies)
        val json = runCatching { wireJson.parseToJsonElement(reply.body) as? JsonObject }.getOrNull()
        val error = json?.text("errorCode")?.toIntOrNull()?.takeIf { it != 0 }
        if (error != null || reply.status !in 200..299) {
            throw mapAccountError(error, reply.status, json?.text("errorDesc"), listOf(facts.account, activeUserAccount))
        }
    }

    /** Matches GetEmailAuthCodeRequest (z20, z=false): /AccountServer/IUserInfoMng/getEMailCodeAfterAuth, XML. */
    private suspend fun sendEmailVerificationCode(
        transport: WireTransport,
        facts: AccountLoginFacts,
        channel: VerificationChannel
    ) {
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            append("<GetEMailAuthCodeReq>")
            append("<version>69261</version>")
            append("<userID></userID>")
            append("<email>").append(xmlText(channel.name)).append("</email>")
            append("<emailReqType>6</emailReqType>")
            append("<languageCode>").append(xmlText(facts.language)).append("</languageCode>")
            append("<reqClientType>7</reqClientType>")
            append("<accountType>").append(xmlText(activeAccountType)).append("</accountType>")
            append("<userAccount>").append(xmlText(activeUserAccount)).append("</userAccount>")
            append("<sceneID>1</sceneID>")
            append("</GetEMailAuthCodeReq>")
        }
        // z20: authType=1 (no Authorization when logged out), isNeedUseSession=true.
        val reply = accountCall {
            transport.postText(
                Url("$activeSiteHost/AccountServer/IUserInfoMng/getEMailCodeAfterAuth${query(facts)}"),
                accountHeaders(useAuthTimestamp = false, useSession = true),
                "text/html; charset=UTF-8",
                xml
            )
        }
        val resultCode = Regex("<result[^>]*resultCode=\"([^\"]+)\"").find(reply.body)?.groupValues?.get(1)?.toIntOrNull()
        val errorCode = Regex("<errorCode>([^<]+)</errorCode>").find(reply.body)?.groupValues?.get(1)?.trim()?.toIntOrNull()
        val errorDesc = Regex("<errorDesc>([\\s\\S]*?)</errorDesc>").find(reply.body)?.groupValues?.get(1)?.trim()
        val effectiveError = errorCode?.takeIf { it != 0 } ?: resultCode?.takeIf { it != 0 }
        if (effectiveError != null || reply.status !in 200..299) {
            throw mapAccountError(effectiveError, reply.status, errorDesc, listOf(facts.account, activeUserAccount))
        }
    }

    private fun accountHeaders(useAuthTimestamp: Boolean, useSession: Boolean): Headers = Headers.build {
        if (useAuthTimestamp) append(HttpHeaders.Authorization, now().toString())
        if (useSession) cookies.headerValue()?.let { append(HttpHeaders.Cookie, it) }
    }

    private fun query(facts: AccountLoginFacts) = buildString {
        append("?Version=69261")
        append("&cVersion=").append(facts.clientVersion.encodeWireParameter())
        append("&blackScreen=").append(facts.blackScreen)
        append("&appBrand=HUAWEI")
        append("&osBrand=").append(facts.osBrand.encodeWireParameter())
        if (facts.deviceBrand.isNotEmpty()) append("&deviceBrand=").append(facts.deviceBrand.encodeWireParameter())
        append("&ctrID=").append(generateCtrId(now, random))
    }

    private data class SiteLookupResult(
        val siteId: Int,
        val existAccountFlag: String,
        val options: List<AccountSiteOption>
    )

    private data class TransferKey(val id: String, val key: String)

    private data class ParsedChallenge(val channels: List<VerificationChannel>, val riskFlag: String)

    private fun parseVerificationChallenge(rawErrorDesc: String?): ParsedChallenge {
        if (rawErrorDesc.isNullOrBlank()) return ParsedChallenge(emptyList(), "")
        val obj = runCatching { wireJson.parseToJsonElement(rawErrorDesc) as? JsonObject }.getOrNull()
            ?: return ParsedChallenge(emptyList(), "")
        val riskFlag = obj.text("riskFlag").orEmpty()
        val list = obj.items("authCodeSentList").mapNotNull { item ->
            val entry = item.objectValue() ?: return@mapNotNull null
            val name = entry.text("name").orEmpty()
            val accountType = entry.text("accountType").orEmpty()
            val sent = entry.text("sent") == "1"
            if (name.isBlank() && accountType.isBlank()) null else VerificationChannel(name, accountType, sent)
        }
        return ParsedChallenge(list, riskFlag)
    }
}

private const val DEFAULT_ACCOUNT_HOST = "hwid-drcn.platform.hicloud.com"
private const val DEFAULT_ACCOUNT_BASE = "https://$DEFAULT_ACCOUNT_HOST"
private const val DEFAULT_OAUTH_HOST = "oauth-login.platform.dbankcloud.com"
private const val SHA512_SALT = "7D8F98E7BB522785F6A10EDFAEDEB66371D3BA3BC921CD6F62F05EF5090ACF54"
private val PHONE_00_REGEX = Regex("^00[1-9]\\d+$")
private val TRUSTED_HUAWEI_HOST_SUFFIXES = listOf(".hicloud.com", ".dbankcloud.com", ".huawei.com")

internal fun generateCtrId(now: () -> Long, random: WireRandom): String {
    val bytes = random.bytes(19)
    val digits = CharArray(19) { idx -> ('0'.code + ((bytes[idx].toInt() and 0xFF) % 10)).toChar() }
    return now().toString() + String(digits)
}

fun sha512AccountDigest(input: String): String {
    val digest = MessageDigest.getInstance("SHA-512").digest("$input:$SHA512_SALT".encodeToByteArray())
    return digest.toHex()
}

internal fun formatPhoneTo00(phone: String): String {
    val trimmed = phone.trim()
    return if (trimmed.startsWith("+")) trimmed.replaceFirst("+", "00") else trimmed
}

internal fun normalizeInitialAccount(raw: String, accountType: String): String {
    val trimmed = raw.trim()
    return if (accountType == "2") formatPhoneTo00(trimmed) else trimmed.lowercase(Locale.ENGLISH)
}

internal fun applyCountryPrefix(account: String, accountType: String, countryCode: String): String {
    if (accountType != "2" || countryCode.isBlank()) return account
    val prefix = if (countryCode.startsWith("00")) countryCode else "00$countryCode"
    val cleaned = if (account.startsWith("0") && !account.startsWith("00")) account.removePrefix("0") else account
    return if (cleaned.startsWith(prefix) || cleaned.startsWith("00")) cleaned else prefix + cleaned
}

internal fun rsaEncryptUpperHex(plaintext: String, hexPublicKey: String): String {
    val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(hexPublicKey.fromHex()))
    val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
    cipher.init(Cipher.ENCRYPT_MODE, publicKey)
    return cipher.doFinal(plaintext.encodeToByteArray()).toUpperHex()
}

fun hwIdAesGcmEncrypt(plaintext: String, keyHex: String, random: WireRandom = WireRandom()): String {
    if (plaintext.isEmpty() || keyHex.isEmpty()) return plaintext
    val keyBytes = keyHex.fromHex()
    require(keyBytes.size >= 16)
    val iv = random.bytes(12)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
    val ctTag = cipher.doFinal(plaintext.encodeToByteArray())
    return "4:${iv.toHex()}:${ctTag.toHex()}"
}

fun hwIdAesGcmDecrypt(ciphertext: String, keyHex: String): String {
    if (ciphertext.isEmpty() || keyHex.isEmpty()) return ciphertext
    val parts = ciphertext.split(':')
    if (parts.size != 3) return ciphertext
    val iv = parts[1].fromHex()
    val ctTag = parts[2].fromHex()
    val keyBytes = keyHex.fromHex()
    if (iv.size != 12 || keyBytes.size < 16) return ciphertext
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
    return cipher.doFinal(ctTag).decodeToString()
}

fun ByteArray.toUpperHex(): String = toHex().uppercase(Locale.ROOT)

internal fun normalizeHuaweiHost(raw: String?): String? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    val candidate = if ("://" in text) text else "https://$text"
    val parsed = runCatching { Url(candidate).canonicalHttpUrl() }.getOrNull() ?: return null
    if (parsed.protocol != URLProtocol.HTTPS || parsed.hasCredentials) return null
    val host = parsed.host.lowercase(Locale.ROOT)
    val trusted = TRUSTED_HUAWEI_HOST_SUFFIXES.any { suffix -> host.endsWith(suffix) }
    return if (trusted) host else null
}

internal fun normalizeHuaweiBaseUrl(raw: String?): String? = normalizeHuaweiHost(raw)?.let { "https://$it" }

private suspend fun <T> accountCall(block: suspend () -> T): T = try {
    block()
} catch (_: IOException) {
    throw ProtocolException("ACCOUNT_IO", Problem.NETWORK)
}

private fun mapAccountError(errorCode: Int?, status: Int, errorDesc: String?, secrets: List<String>): ProtocolException {
    val code = errorCode?.toString() ?: status.toString()
    val problem = when (errorCode) {
        70002039 -> Problem.VERIFICATION
        70001102, 70001104 -> Problem.THROTTLED
        70002001, 70002002 -> Problem.ACCOUNT
        70002015, 70002016 -> Problem.REAUTH
        else -> if (errorCode == null && status !in 200..299) Problem.NETWORK else Problem.LOGIN
    }
    val safeDetail = if (errorCode == 70002080) null else responseDescription(errorDesc, secrets)
    return ProtocolException(code, problem, safeDetail)
}

private fun xmlText(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
