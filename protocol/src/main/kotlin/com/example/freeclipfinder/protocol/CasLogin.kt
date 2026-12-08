package com.example.freeclipfinder.protocol

import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class LoginSite(val loginId: String, val siteId: String)

data class LoginEndpoints(
  val cas: String = "https://id1.cloud.huawei.com",
  val portal: String = "https://cloud.huawei.com:443",
  val oauth: String = "https://oauth-login.cloud.huawei.com",
  val oauth1: String = "https://oauth-login1.cloud.huawei.com",
) {
  val login = "$cas/CAS/portal/login.html"
  val portalLogin = "$portal/others/login.action"
  val redirect = "$portal/homeTransit"
  private val origins = listOf(cas, portal, oauth, oauth1).map { it.toHttpUrl() }

  fun allowed(url: HttpUrl) = origins.any { it.scheme == url.scheme && it.host == url.host && it.port == url.port }
}

class LoginThrottle(
  private val now: () -> Long = System::currentTimeMillis,
  private val reserve: (suspend (String, Long) -> Boolean)? = null,
) {
  private val attempts = mutableMapOf<String, ArrayDeque<Long>>()

  suspend fun attempt(account: String) {
    val time = now()
    val normalized = account.lowercase()
    if (!(reserve?.invoke(normalized, time) ?: reserveInMemory(normalized, time))) {
      throw ProtocolException("LOGIN_THROTTLED", Problem.THROTTLED)
    }
  }

  @Synchronized
  private fun reserveInMemory(account: String, time: Long): Boolean {
    attempts.values.forEach { times -> while (times.firstOrNull()?.let { it + WINDOW_MS <= time } == true) times.removeFirst() }
    attempts.values.removeIf { it.isEmpty() }
    val times = attempts.getOrPut(account) { ArrayDeque() }
    if (times.size >= MAX_ATTEMPTS) return false
    times.addLast(time)
    return true
  }

  companion object {
    const val WINDOW_MS = 15 * 60_000L
    const val MAX_ATTEMPTS = 3
  }
}

class CasLogin(
  private val transport: WireTransport,
  private val cookies: PortalCookies,
  private val throttle: LoginThrottle,
  private val endpoints: LoginEndpoints = LoginEndpoints(),
  private val random: WireRandom = WireRandom(),
  private val now: () -> Long = System::currentTimeMillis,
) {
  suspend fun login(
    accountInput: String,
    password: String,
    deviceId: String?,
    onFingerprint: suspend (String, String) -> Unit,
    select: suspend (List<LoginSite>) -> LoginSite,
  ): List<CookieRecord> {
    val account = account(accountInput)
    if (account.isBlank() || password.isBlank()) throw ProtocolException("LOGIN_INPUT", Problem.ACCOUNT)
    throttle.attempt(account)
    return Flow(account, password, deviceId, onFingerprint, select).run()
  }

  private inner class Flow(
    val user: String,
    val password: String,
    var deviceId: String?,
    val onFingerprint: suspend (String, String) -> Unit,
    val select: suspend (List<LoginSite>) -> LoginSite,
  ) {
    var version = "UP_CAS_6.26.2.100"

    suspend fun run(): List<CookieRecord> {
      get(endpoints.login)
      val switches = ajax("common/getBaseSwitchInfo")
      version = switches.text("cookieVersion")?.takeIf(String::isNotBlank) ?: version
      val page = ajax("login/getPageInfo", mapOf("pageName" to "login"))
      val callback = authorize(Context(endpoints.portalLogin, PORTAL_SCOPE, "1", "1000002", endpoints.login), tokens(page))
      get(callback)
      oauth()
      get(endpoints.portal + "/home")
      val fields = cookies.fields(endpoints.portal.toHttpUrl())
      if (listOf("token", "loginID", "siteID", "CSRFToken").any { fields[it].isNullOrBlank() } ||
        !PortalCookies.valid(fields)) throw ProtocolException("LOGIN_NOT_LANDED", Problem.LOGIN)
      return cookies.records().filter { record ->
        val portal = endpoints.portal.toHttpUrl()
        portal.host == record.host || portal.host.endsWith("." + record.host)
      }
    }

    private suspend fun authorize(context: Context, pageTokens: Map<String, String>): String {
      register(context, pageTokens)
      val risks = mapOf("userAccount" to user, "lowLogin" to "", "service" to context.service, "scope" to context.scope)
      ajax("chkRisk", risks + ("operType" to "0"), context)
      val lookup = risks + mapOf("userAccount" to if ('@' in user) user else "0086$user", "registerCountry" to "CN")
      val sites = ajax("chkRisk", lookup + ("operType" to "12"), context).items("siteInfoList").map {
        val site = it.objectValue() ?: malformed("siteInfoList")
        LoginSite(site.required("loginID"), site.required("siteID"))
      }
      val chosen = when (sites.size) {
        0 -> null
        1 -> sites.single()
        else -> select(sites).also { selection ->
          if (selection !in sites) throw ProtocolException("10000004", Problem.ACCOUNT)
          ajax("chkRisk", lookup + mapOf("operType" to "13", "anonymousLoginID" to selection.loginId), context)
        }
      }
      return ajax("remoteLogin", pageTokens + mapOf(
        "loginUrl" to context.service, "service" to context.service, "scenesType" to "0",
        "scope" to context.scope, "quickAuth" to "false", "isThirdBind" to "0", "lowLogin" to "false",
        "userAccount" to user, "password" to password, "siteID" to (chosen?.siteId ?: "1"),
      ), context).required("callbackURL")
    }

    private suspend fun register(context: Context, pageTokens: Map<String, String>) {
      repeat(2) {
        val fp = Fingerprint.generate(deviceId, random, now())
        val registration = ajax("dev", pageTokens + mapOf(
          "fp" to fp,
          "reqClientType" to if (context.service == endpoints.portalLogin) "7" else context.clientType,
          "loginChannel" to if (context.service == endpoints.portalLogin) "7000000" else context.channel,
        ), context)
        val sid = registration.text("sid")
        if (sid != null && Fingerprint.validDeviceId(sid)) {
          deviceId = sid.lowercase()
          onFingerprint(deviceId!!, fp)
          return
        }
        deviceId = null
      }
      malformed("sid")
    }

    private suspend fun oauth() {
      val parameters = buildJsonObject {
        put("response_type", "code")
        put("client_id", 4805300)
        put("redirect_uri", endpoints.redirect)
        put("access_type", "offline")
        put("scope", "openid")
        put("lang", "zh-cn")
      }
      val referer = (endpoints.oauth + "/oauth2/v3/authorize").toHttpUrl().newBuilder().apply {
        parameters.forEach { (key, value) -> addQueryParameter(key, value.stringValue()) }
      }.build().toString()
      val headers = xhr(endpoints.oauth, referer) + mapOf(
        "interfaceVersion" to "v3", "fromLoginAuth" to "false", "Content-Type" to "application/json",
      )
      val ways = checked(transport.postJson(endpoints.oauth + "/oauth2/ajax/getLoginWay", headers, parameters).json())
      val signature = ways.obj("signatureInfo") ?: malformed("signatureInfo")
      val start = ways.obj("loginInteractInfo")?.obj("cas")?.required("casLoginRedirectUrl") ?: malformed("casLoginRedirectUrl")
      val bridge = get(start, headers - "Content-Type")
      val ticket = safeUrl(bridge.url).queryParameter("ticket") ?: bridgeTicket(bridge)
      val payload = buildJsonObject {
        signature.forEach { (key, value) -> put(key, value) }
        put("ticket", ticket)
        put("siteID", "1")
        put("countryCode", "CN")
      }
      val loginUrl = (endpoints.oauth1 + "/oauth2/ajax/login").toHttpUrl().newBuilder()
        .addQueryParameter("reflushCode", random.reflush()).addQueryParameter("display", "page").build()
      val auth = checked(transport.postJson(loginUrl.toString(), headers, payload).json()).required("code")
      val homeTransit = auth.toHttpUrlOrNull()?.let { safeUrl(auth).toString() }
        ?: endpoints.redirect.toHttpUrl().newBuilder().addQueryParameter("code", auth).build().toString()
      get(homeTransit)
    }

    private suspend fun bridgeTicket(bridge: WireReply): String {
      val url = safeUrl(bridge.url)
      fun parameter(name: String): String? = url.queryParameter(name) ?: htmlValue(bridge.body, name)
      val service = parameter("service") ?: malformed("loginAuth.service")
      safeUrl(service)
      val context = Context(service, parameter("scope") ?: "openid",
        parameter("reqClientType") ?: "90", parameter("loginChannel") ?: "90000300", bridge.url)
      val pageToken = parameter("pageToken")
      val pageTokenKey = parameter("pageTokenKey")
      val pageTokens = if (!pageToken.isNullOrBlank() && !pageTokenKey.isNullOrBlank()) {
        mapOf("pageToken" to pageToken, "pageTokenKey" to pageTokenKey)
      } else {
        tokens(ajax("login/getPageInfo", mapOf("pageName" to "login"), context))
      }
      val response = get(authorize(context, pageTokens))
      return safeUrl(response.url).queryParameter("ticket") ?: malformed("ticket")
    }

    private suspend fun ajax(action: String, extra: Map<String, String> = emptyMap(), context: Context? = null): JsonObject {
      val url = (endpoints.cas + "/CAS/IDM_W/ajaxHandler/" + action).toHttpUrl().newBuilder()
        .addQueryParameter("reflushCode", random.reflush()).addQueryParameter("cVersion", version).build()
      val form = mapOf(
        "reqClientType" to (context?.clientType ?: "1"), "loginChannel" to (context?.channel ?: "1000002"),
        "clientID" to "4805300", "lang" to "zh-cn", "languageCode" to "zh-cn",
      ) + extra
      return checked(transport.postForm(url.toString(), xhr(endpoints.cas, context?.referer ?: endpoints.login), form).json())
    }

    private fun checked(root: JsonObject): JsonObject {
      val result = root.obj("result") ?: root
      val code = root.text("errorCode") ?: result.text("errorCode")
      val desc = root.text("errorDesc") ?: result.text("errorDesc")
      val needsVerification = root.containsKey("twoFactorList") || result.containsKey("twoFactorList") ||
        desc?.contains("twoFactorList", ignoreCase = true) == true
      if (!needsVerification && (code == null || code == "0")) return result
      val problem = when {
        needsVerification || code in verificationCodes -> Problem.VERIFICATION
        code == "10000004" -> Problem.ACCOUNT
        code in riskCodes -> Problem.THROTTLED
        else -> Problem.LOGIN
      }
      val secrets = listOf(password, user) + cookies.fields(endpoints.portal.toHttpUrl()).values
      throw ProtocolException(code ?: "twoFactorList", problem, responseDescription(desc, secrets))
    }

    private fun tokens(result: JsonObject) = mapOf("pageToken" to result.required("pageToken"), "pageTokenKey" to result.required("pageTokenKey"))

    private suspend fun get(url: String, headers: Map<String, String> = navigation): WireReply {
      safeUrl(url)
      return transport.get(url, headers).requireSuccess().also { safeUrl(it.url) }
    }
  }

  private class Context(val service: String, val scope: String, val clientType: String, val channel: String, val referer: String)

  private fun safeUrl(url: String): HttpUrl =
    url.toHttpUrlOrNull()?.takeIf { endpoints.allowed(it) && it.username.isEmpty() && it.password.isEmpty() }
      ?: throw ProtocolException("LOGIN_REDIRECT", Problem.FORMAT)

  private fun xhr(origin: String, referer: String) = mapOf(
    "X-Requested-With" to "XMLHttpRequest", "Origin" to origin, "Referer" to referer,
    "User-Agent" to UA, "Accept" to "application/json, text/plain, */*",
  )

  private fun htmlValue(html: String, name: String): String? {
    val inputs = Regex("""<input\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(html)
    val attributes = Regex("""([\w-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    return inputs.map { tag ->
      attributes.findAll(tag.value).associate { match -> match.groupValues[1].lowercase() to match.groupValues[2].ifEmpty { match.groupValues[3] } }
    }.firstOrNull { it["name"] == name || it["id"] == name }?.get("value")?.replace("&amp;", "&")
  }

  companion object {
    const val PORTAL_SCOPE = "https://www.huawei.com/auth/account/pwdlowlogin"
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/157.0.0.0 Safari/537.36"
    private val verificationCodes = setOf("10012072", "70002080", "70008800", "70008804")
    private val riskCodes = setOf("10000201", "10000202", "10001201")

    private val navigation = mapOf(
      "User-Agent" to UA, "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
      "Sec-Fetch-Mode" to "navigate", "Sec-Fetch-Dest" to "document", "Upgrade-Insecure-Requests" to "1",
    )

    fun account(input: String): String {
      val trimmed = input.trim()
      if ('@' in trimmed) return trimmed
      val digits = trimmed.filter { it in '0'..'9' }
      return when {
        digits.startsWith("0086") -> digits.removePrefix("0086")
        digits.length > 11 && digits.startsWith("86") -> digits.removePrefix("86")
        else -> digits
      }
    }
  }
}
