package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.LoginSite
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.WireReply
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class LoginEndpoints(
    val cas: Url = Url("https://id1.cloud.huawei.com"),
    val portal: Url = Url("https://cloud.huawei.com:443"),
    val oauth: Url = Url("https://oauth-login.cloud.huawei.com"),
    val oauth1: Url = Url("https://oauth-login1.cloud.huawei.com")
) {
    internal val login = cas.route("/CAS/portal/login.html")
    internal val portalLogin = portal.route("/others/login.action")
    internal val redirect = portal.route("/homeTransit")
    private val origins = listOf(cas, portal, oauth, oauth1)

    fun allowed(url: Url) = origins.any { it.sameOrigin(url) }
}

class LoginThrottle(
    private val now: () -> Long = System::currentTimeMillis,
    private val reserve: (suspend (String, Long) -> Boolean)? = null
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
    private val cookies: PortalSession,
    private val throttle: LoginThrottle,
    private val endpoints: LoginEndpoints = LoginEndpoints(),
    private val random: WireRandom = WireRandom(),
    private val now: () -> Long = System::currentTimeMillis
) {
    suspend fun login(
        accountInput: String,
        password: String,
        deviceId: String?,
        onFingerprint: suspend (String, String) -> Unit,
        select: suspend (List<LoginSite>) -> LoginSite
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
        val select: suspend (List<LoginSite>) -> LoginSite
    ) {
        var version = "UP_CAS_6.26.2.100"

        suspend fun run(): List<CookieRecord> {
            get(endpoints.login)
            val switches = ajax("common/getBaseSwitchInfo")
            version = switches.text("cookieVersion")?.takeIf(String::isNotBlank) ?: version
            val page = ajax("login/getPageInfo", mapOf("pageName" to "login"))
            val callback = authorize(Context(endpoints.portalLogin.wireValue(), PORTAL_SCOPE, "1", "1000002", endpoints.login.wireValue()), tokens(page))
            get(callback)
            oauth()
            get(endpoints.portal.route("/home"))
            val fields = cookies.fields(endpoints.portal)
            if (listOf("token", "loginID", "siteID", "CSRFToken").any { fields[it].isNullOrBlank() } ||
                !PortalSession.valid(fields)
            ) {
                throw ProtocolException("LOGIN_NOT_LANDED", Problem.LOGIN)
            }
            return cookies.records().filter { record ->
                val portal = endpoints.portal
                portal.host == record.host || portal.host.endsWith("." + record.host)
            }
        }

        private suspend fun authorize(context: Context, pageTokens: Map<String, String>): Url {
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
            return safeUrl(
                ajax(
                    "remoteLogin",
                    pageTokens + mapOf(
                        "loginUrl" to context.service, "service" to context.service, "scenesType" to "0",
                        "scope" to context.scope, "quickAuth" to "false", "isThirdBind" to "0", "lowLogin" to "false",
                        "userAccount" to user, "password" to password, "siteID" to (chosen?.siteId ?: "1")
                    ),
                    context
                ).required("callbackURL")
            )
        }

        private suspend fun register(context: Context, pageTokens: Map<String, String>) {
            repeat(2) {
                val fp = Fingerprint.generate(deviceId, random, now())
                val registration = ajax(
                    "dev",
                    pageTokens + mapOf(
                        "fp" to fp,
                        "reqClientType" to if (context.service == endpoints.portalLogin.wireValue()) "7" else context.clientType,
                        "loginChannel" to if (context.service == endpoints.portalLogin.wireValue()) "7000000" else context.channel
                    ),
                    context
                )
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
            // The OAuth service only accepts form-encoded bodies; a JSON body is
            // rejected with HTTP 400. CAS ajax endpoints accept both.
            val parameters = linkedMapOf(
                "response_type" to "code",
                "client_id" to "4805300",
                "redirect_uri" to endpoints.redirect.wireValue(),
                "access_type" to "offline",
                "scope" to "openid",
                "lang" to "zh-cn"
            )
            val referer = URLBuilder(endpoints.oauth.route("/oauth2/v3/authorize")).apply {
                parameters.forEach { (key, value) -> wireParameter(key, value) }
            }.buildString()
            val headers = Headers.build {
                appendAll(xhr(endpoints.oauth, referer))
                append("interfaceVersion", "v3")
                append("fromLoginAuth", "false")
            }
            val wayUrl = URLBuilder(endpoints.oauth.route("/oauth2/ajax/getLoginWay")).apply {
                wireParameter("reflushCode", random.reflush())
            }.build()
            val ways = checked(transport.postForm(wayUrl, headers, parameters).json())
            val signature = ways.obj("signatureInfo") ?: malformed("signatureInfo")
            val start = ways.obj("loginInteractInfo")?.obj("cas")?.required("casLoginRedirectUrl") ?: malformed("casLoginRedirectUrl")
            // CAS answers an XHR differently from a navigation: present this hop
            // as a same-site fetch, or the service replies with the loginAuth
            // HTML shell instead of the ticket.
            val bridge = get(
                safeUrl(start),
                Headers.build {
                    appendAll(headers)
                    append("Sec-Fetch-Dest", "empty")
                    append("Sec-Fetch-Mode", "cors")
                    append("Sec-Fetch-Site", "same-site")
                }
            )
            val ticket = checkedUrl(bridge.url).parameters["ticket"] ?: bridgeTicket(bridge)
            val payload = buildMap {
                signature.forEach { (key, value) -> put(key, value.jsonPrimitive.content) }
                put("ticket", ticket)
                put("siteID", "1")
                put("countryCode", "CN")
            }
            val loginUrl = URLBuilder(endpoints.oauth1.route("/oauth2/ajax/login")).apply {
                wireParameter("reflushCode", random.reflush())
                wireParameter("display", "page")
            }.build()
            val auth = checked(transport.postForm(loginUrl, headers, payload).json()).required("code")
            val homeTransit = wireUrlOrNull(auth)?.let(::checkedUrl)
                ?: URLBuilder(endpoints.redirect).apply { wireParameter("code", auth) }.build()
            get(homeTransit)
        }

        private suspend fun bridgeTicket(bridge: WireReply<Url>): String {
            val url = checkedUrl(bridge.url)
            fun parameter(name: String): String? = url.parameters[name] ?: htmlValue(bridge.body, name)
            val service = parameter("service") ?: malformed("loginAuth.service")
            safeUrl(service)
            val context = Context(
                service,
                parameter("scope") ?: "openid",
                parameter("reqClientType") ?: "90",
                parameter("loginChannel") ?: "90000300",
                bridge.url.toString()
            )
            val pageToken = parameter("pageToken")
            val pageTokenKey = parameter("pageTokenKey")
            val pageTokens = if (!pageToken.isNullOrBlank() && !pageTokenKey.isNullOrBlank()) {
                mapOf("pageToken" to pageToken, "pageTokenKey" to pageTokenKey)
            } else {
                tokens(ajax("login/getPageInfo", mapOf("pageName" to "login"), context))
            }
            val response = get(authorize(context, pageTokens))
            return checkedUrl(response.url).parameters["ticket"] ?: malformed("ticket")
        }

        private suspend fun ajax(action: String, extra: Map<String, String> = emptyMap(), context: Context? = null): JsonObject {
            val url = URLBuilder(endpoints.cas.route("/CAS/IDM_W/ajaxHandler/" + action)).apply {
                wireParameter("reflushCode", random.reflush())
                wireParameter("cVersion", version)
            }.build()
            val form = mapOf(
                "reqClientType" to (context?.clientType ?: "1"),
                "loginChannel" to (context?.channel ?: "1000002"),
                "clientID" to "4805300",
                "lang" to "zh-cn",
                "languageCode" to "zh-cn"
            ) + extra
            return checked(transport.postForm(url, xhr(endpoints.cas, context?.referer ?: endpoints.login.wireValue()), form).json())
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
            val secrets = listOf(password, user) + cookies.fields(endpoints.portal).values
            throw ProtocolException(code ?: "twoFactorList", problem, responseDescription(desc, secrets))
        }

        private fun tokens(result: JsonObject) = mapOf("pageToken" to result.required("pageToken"), "pageTokenKey" to result.required("pageTokenKey"))

        private suspend fun get(url: Url, headers: Headers = navigation): WireReply<Url> = transport.get(checkedUrl(url), headers).requireSuccess().also { checkedUrl(it.url) }
    }

    private class Context(val service: String, val scope: String, val clientType: String, val channel: String, val referer: String)

    private fun safeUrl(url: String): Url = wireUrlOrNull(url)?.let(::checkedUrl) ?: throw ProtocolException("LOGIN_REDIRECT", Problem.FORMAT)

    private fun checkedUrl(url: Url): Url = url.takeIf { endpoints.allowed(it) && !it.hasCredentials } ?: throw ProtocolException("LOGIN_REDIRECT", Problem.FORMAT)

    private fun xhr(origin: Url, referer: String) = Headers.build {
        append("X-Requested-With", "XMLHttpRequest")
        append(HttpHeaders.Origin, origin.wireValue().removeSuffix("/"))
        append("Referer", referer)
        append(HttpHeaders.UserAgent, UA)
        append(HttpHeaders.Accept, "application/json, text/plain, */*")
    }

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
        private val verificationCodes = setOf("10012072", "10002080", "70002080", "70008800", "70008804")
        private val riskCodes = setOf("10000201", "10000202", "10001201")

        private val navigation = Headers.build {
            append(HttpHeaders.UserAgent, UA)
            append(HttpHeaders.Accept, "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            append("Sec-Fetch-Mode", "navigate")
            append("Sec-Fetch-Dest", "document")
            append("Upgrade-Insecure-Requests", "1")
        }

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
