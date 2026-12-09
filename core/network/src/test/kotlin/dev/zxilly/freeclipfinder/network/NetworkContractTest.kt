package dev.zxilly.freeclipfinder.network

import dev.zxilly.freeclipfinder.model.Battery
import dev.zxilly.freeclipfinder.model.ComponentInfo
import dev.zxilly.freeclipfinder.model.CoordinateSystem
import dev.zxilly.freeclipfinder.model.DeviceEntry
import dev.zxilly.freeclipfinder.model.DeviceGroup
import dev.zxilly.freeclipfinder.model.LoginSite
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.protocol.CasLogin
import dev.zxilly.freeclipfinder.protocol.FindNetworkApi
import dev.zxilly.freeclipfinder.protocol.Fingerprint
import dev.zxilly.freeclipfinder.protocol.LoginEndpoints
import dev.zxilly.freeclipfinder.protocol.LoginThrottle
import dev.zxilly.freeclipfinder.protocol.NetworkIdentity
import dev.zxilly.freeclipfinder.protocol.PortalApi
import dev.zxilly.freeclipfinder.protocol.PortalSession
import dev.zxilly.freeclipfinder.protocol.fromHex
import dev.zxilly.freeclipfinder.protocol.json
import dev.zxilly.freeclipfinder.protocol.sameOrigin
import dev.zxilly.freeclipfinder.protocol.text
import dev.zxilly.freeclipfinder.protocol.toHex
import dev.zxilly.freeclipfinder.protocol.wireJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.Headers
import io.ktor.http.HeadersBuilder
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import java.io.Closeable
import java.net.URLDecoder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkContractTest {
    @Test fun redirectSecurityRejectsBeforeForwardingCredentials() = runBlocking {
        val origin = "https://cas.example.test"
        for (location in listOf(
            "https://other.example.test/collect",
            "https://user:password@cas.example.test/collect",
            "//user@cas.example.test/collect",
            "http://cas.example.test/collect"
        )) {
            WireFixture().use { fixture ->
                fixture.redirect(location, HttpStatusCode.TemporaryRedirect)
                val wire = fixture.wire("application/json", redirects = { it.host == "cas.example.test" })
                val error = runCatching {
                    wire.postForm(Url("$origin/start"), headersOf("Authorization", "Bearer fixture"), mapOf("password" to "fixture"))
                }.exceptionOrNull()
                assertTrue(error is java.io.IOException)
                assertEquals(1, fixture.requestCount)
                assertEquals("/start", fixture.request().target)
            }
        }
    }

    @Test fun relativeRedirectKeepsFinalUrlAndAppliesRotationBeforeFollowing() = runBlocking {
        WireFixture().use { fixture ->
            val base = fixture.base()
            val jar = PortalCookies()
            fixture.redirect("../land?code=x%2By", HttpStatusCode.Found, "CSRFToken=next; Path=/")
            fixture.respond("ready")
            val wire = fixture.wire("application/json", jar) { it.sameOrigin(Url(base)) }
            val reply = wire.postForm(Url("$base/auth/start?old=yes"), Headers.Empty, mapOf("sample" to "A *~+ é"))
            assertEquals("$base/land?code=x%2By", reply.url.toString())
            assertEquals("ready", reply.body)
            assertEquals("sample=A+*%7E%2B+%C3%A9", fixture.request().body)
            val final = fixture.request()
            assertEquals("CSRFToken=next", final.headers["Cookie"])
            assertNull(final.headers["Content-Type"])
            assertEquals("", final.body)
        }
    }

    @Test fun passwordLoginSelectsAccountAndFinishesOAuth() = runBlocking {
        WireFixture().use { server ->
            val base = server.base()
            val sid = "d".repeat(84)
            server.respond("portal login")
            server.respond("""{"cookieVersion":"UP_CAS_fixture"}""")
            server.respond("""{"pageToken":"page","pageTokenKey":"key"}""")
            server.respond("""{"sid":"$sid"}""")
            server.respond("""{"errorCode":"0"}""")
            server.respond("""{"siteInfoList":[{"loginID":"account1","siteID":"1"},{"loginID":"account2","siteID":"2"}]}""")
            server.respond("""{"errorCode":"0"}""")
            server.respond("""{"callbackURL":"$base/callback?ticket=cas"}""")
            server.redirect("/callback-complete")
            server.respond("CAS complete", "loginID=test; Path=/", "siteID=2; Path=/")
            server.respond("""{"signatureInfo":{"signature":"sig","nonce":"nonce"},"loginInteractInfo":{"cas":{"casLoginRedirectUrl":"$base/ticket"}}}""")
            server.redirect("$base/ticket-complete?ticket=oauth-fixture")
            server.respond("ticket arrived")
            server.respond("""{"code":"bare-code"}""")
            server.respond("home transit", "JSESSIONID=session; Path=/", "token=fixture; Path=/")
            server.respond("home", "CSRFToken=csrf; Path=/", "USER_ID=user; Path=/")
            val jar = PortalCookies()
            var savedId = ""
            val records = server.login(jar).login("+86 138-1234-5678", "fixture-pass", null, { id, fp ->
                savedId = id
                assertFalse(Fingerprint.unseal(fp).containsKey("localStorage"))
            }) { sites ->
                assertEquals(listOf("1", "2"), sites.map(LoginSite::siteId))
                sites.last()
            }
            assertEquals(sid, savedId)
            assertTrue(PortalSession.valid(PortalCookies(records).fields(server.url("/"))))
            val requests = List(16) { server.request() }
            assertEquals("/CAS/portal/login.html", requests[0].target)
            assertTrue(requests[1].target.startsWith("/CAS/IDM_W/ajaxHandler/common/getBaseSwitchInfo?"))
            assertTrue(requests[1].target.endsWith("&cVersion=UP_CAS_6.26.2.100"))
            assertTrue(requests[2].target.endsWith("&cVersion=UP_CAS_fixture"))
            assertEquals("login", requests[2].form()["pageName"])
            assertEquals("7", requests[3].form()["reqClientType"])
            assertEquals("7000000", requests[3].form()["loginChannel"])
            assertEquals("page", requests[3].form()["pageToken"])
            assertEquals("0", requests[4].form()["operType"])
            assertEquals("13812345678", requests[4].form()["userAccount"])
            assertEquals("008613812345678", requests[5].form()["userAccount"])
            assertEquals("12", requests[5].form()["operType"])
            assertEquals("13", requests[6].form()["operType"])
            assertEquals("account2", requests[6].form()["anonymousLoginID"])
            assertEquals("fixture-pass", requests[7].form()["password"])
            assertEquals("2", requests[7].form()["siteID"])
            assertEquals("$base/others/login.action", requests[7].form()["service"])
            assertEquals("https://www.huawei.com/auth/account/pwdlowlogin", requests[7].form()["scope"])
            assertEquals("/callback?ticket=cas", requests[8].target)
            assertEquals("navigate", requests[8].headers["Sec-Fetch-Mode"])
            assertEquals("/callback-complete", requests[9].target)
            assertTrue(requests[10].target.startsWith("/oauth2/ajax/getLoginWay?reflushCode=0."))
            assertEquals("v3", requests[10].headers["interfaceVersion"])
            assertTrue(requests[10].headers[HttpHeaders.ContentType]!!.startsWith("application/x-www-form-urlencoded"))
            assertEquals("openid", requests[10].form()["scope"])
            assertEquals("$base/homeTransit", requests[10].form()["redirect_uri"])
            assertEquals("4805300", requests[10].form()["client_id"])
            assertEquals("/ticket", requests[11].target)
            assertEquals("empty", requests[11].headers["Sec-Fetch-Dest"])
            assertEquals("cors", requests[11].headers["Sec-Fetch-Mode"])
            assertEquals("same-site", requests[11].headers["Sec-Fetch-Site"])
            assertEquals("/ticket-complete?ticket=oauth-fixture", requests[12].target)
            assertEquals("oauth-fixture", requests[13].form()["ticket"])
            assertEquals("sig", requests[13].form()["signature"])
            assertEquals("1", requests[13].form()["siteID"])
            assertEquals("CN", requests[13].form()["countryCode"])
            assertTrue(requests[13].target.startsWith("/oauth2/ajax/login?reflushCode=0."))
            assertTrue(requests[13].target.endsWith("&display=page"))
            assertEquals("/homeTransit?code=bare-code", requests[14].target)
            assertEquals("/home", requests[15].target)
        }
    }

    @Test fun loginAuthBridgeRepeatsRiskAndExchangesTicket() = runBlocking {
        WireFixture().use { server ->
            val base = server.base()
            val sid = "a".repeat(84)
            val service = "$base/oauth2/bridgeCallback"
            server.respond("login")
            server.respond("""{"cookieVersion":"fixture"}""")
            server.respond("""{"pageToken":"page","pageTokenKey":"key"}""")
            server.respond("""{"sid":"$sid"}""")
            server.respond("""{"errorCode":"0"}""")
            server.respond("""{"siteInfoList":[{"loginID":"one","siteID":"1"}]}""")
            server.respond("""{"callbackURL":"$base/callback?ticket=cas"}""")
            server.respond("CAS landing")
            server.respond("""{"signatureInfo":{"signature":"sig"},"loginInteractInfo":{"cas":{"casLoginRedirectUrl":"$base/loginAuth"}}}""")
            server.respond("""<input name="service" value="$service"><input name="reqClientType" value="91"><input name="loginChannel" value="90000301"><input name="pageToken" value="bridgePage"><input name="pageTokenKey" value="bridgeKey">""")
            server.respond("""{"sid":"$sid"}""")
            server.respond("""{"errorCode":"0"}""")
            server.respond("""{"siteInfoList":[{"loginID":"one","siteID":"1"}]}""")
            server.respond("""{"callbackURL":"$service?ticket=bridged"}""")
            server.respond("authorized")
            server.respond("""{"code":"$base/homeTransit?code=full-url"}""")
            server.respond("landed", "JSESSIONID=s; Path=/", "token=t; Path=/", "loginID=l; Path=/", "siteID=1; Path=/")
            server.respond("home", "CSRFToken=c; Path=/", "USER_ID=u; Path=/")
            val jar = PortalCookies()
            val result = server.login(jar).login("Me@Example.net", "fixture-pass", null, { _, _ -> }, { error("Unexpected account selection") })
            assertTrue(PortalSession.valid(PortalCookies(result).fields(server.url("/"))))
            val requests = List(18) { server.request() }
            assertEquals("91", requests[10].form()["reqClientType"])
            assertEquals("90000301", requests[10].form()["loginChannel"])
            assertEquals("bridgePage", requests[10].form()["pageToken"])
            assertEquals("Me@Example.net", requests[12].form()["userAccount"])
            assertEquals(service, requests[13].form()["service"])
            assertEquals("bridged", requests[15].form()["ticket"])
            assertEquals("/homeTransit?code=full-url", requests[16].target)
        }
    }

    @Test fun verificationStopsBeforePasswordAndFourthAttemptIsLocal() = runBlocking {
        WireFixture().use { server ->
            val login = server.login(PortalCookies())
            val sid = "0".repeat(84)
            repeat(3) {
                server.respond("login")
                server.respond("""{"cookieVersion":"version"}""")
                server.respond("""{"pageToken":"p","pageTokenKey":"k"}""")
                server.respond("""{"sid":"$sid"}""")
                server.respond("""{"errorCode":70008804,"errorDesc":"twoFactorList"}""")
                val failure = runCatching { login.login("u@example.com", "fixture-pass", null, { _, _ -> }, { error("Unexpected selection") }) }.exceptionOrNull() as ProtocolException
                assertEquals(Problem.VERIFICATION, failure.problem)
                assertEquals("70008804", failure.code)
            }
            val blocked = runCatching { login.login("U@example.com", "fixture-pass", null, { _, _ -> }, { error("Unexpected selection") }) }.exceptionOrNull() as ProtocolException
            assertEquals("LOGIN_THROTTLED", blocked.code)
            assertEquals(15, server.requestCount)
            repeat(15) { assertFalse(server.request().form().containsKey("password")) }
        }
    }

    @Test fun portalDevicesPollingRotatingSessionAndBellHeaders() = runBlocking {
        WireFixture().use { server ->
            val url = server.url("/")
            val base = server.base()
            val cookies = PortalCookies(PortalCookies.pasted("JSESSIONID=session; CSRFToken=first; USER_ID=user", url))
            val api = PortalApi(server.wire("application/json;charset=UTF-8", cookies), cookies, Url(base))
            server.respond(
                """{"code":0,"deviceList":[{"deviceId":"own","deviceName":"FreeClip","deviceType":3,"perDeviceType":"1","deviceSn":"SN","capability":["bell"]}]}""",
                "JSESSIONID=session; Path=/",
                "CSRFToken=rotated; Path=/"
            )
            server.respond("""{"code":0,"shareGrantInfoList":[{"senderUserId":"family","deviceList":[{"deviceId":"shared","deviceType":3,"capability":["bell"]}]}]}""")
            server.respond("""{"code":0,"deviceList":[{"deviceId":"tag","deviceType":4}]}""")
            val devices = api.devices()
            assertEquals(listOf(DeviceGroup.OWNED, DeviceGroup.SHARED, DeviceGroup.TAG), devices.map(DeviceEntry::group))
            server.respond("""{"code":0}""")
            server.respond("""{"code":1,"cptLocateInfoList":[{"cptList":"0","batteryStatus":"{\"percentage\":\"83\",\"isCharging\":\"1\"}"}]}""")
            server.respond("""{"code":0,"exeResult":"900","locateInfo":"{\"coordinateInfo\":{\"latitude\":39.91,\"longitude\":116.41,\"sysType\":\"2\"}}","cptLocateInfoList":[{"cptList":"1","batteryStatus":{"percentage":42,"isCharging":"0"}}]}""")
            val found = api.locate(devices[1])
            assertTrue(found.stale)
            assertEquals(CoordinateSystem.BD09, found.positions.single().system)
            assertEquals(listOf(Battery(83, true), Battery(42, false)), found.components.map(ComponentInfo::battery))
            val first = server.request()
            assertEquals("/findDevice/getMobileDeviceList", first.target)
            assertEquals("2", first.json().text("tabLocation"))
            assertEquals("first", first.headers["CSRFToken"])
            assertEquals("application/json;charset=UTF-8", first.headers["Content-Type"])
            assertEquals("web", first.headers["x-hw-framework-type"])
            assertEquals(first.json().text("traceId"), first.headers["x-hw-trace-id"])
            val shared = server.request()
            assertEquals("rotated", shared.headers["CSRFToken"])
            assertEquals("/findDevice/getShareGrantInfo", shared.target)
            assertEquals("1", server.request().json().text("tabLocation"))
            val start = server.request()
            assertEquals("/findDevice/locate", start.target)
            assertEquals("family", start.json().text("senderUserId"))
            assertEquals("2", start.json().text("relationType"))
            for (seq in 0..1) {
                val poll = server.request()
                assertEquals("/findDevice/queryLocateResult", poll.target)
                assertEquals(seq.toString(), poll.json().text("sequence"))
                assertEquals("false", poll.json().text("presetDevice"))
                assertEquals(start.headers["x-hw-trace-id"], poll.headers["x-hw-trace-id"])
            }
            server.respond("""{"code":7,"info":"Try again"}""")
            server.respond("""{"code":0}""")
            api.bell(devices[0], stop = false)
            assertTrue(api.bellRemainingMillis(devices[0]) in 25_000..30_000)
            val cooldown = runCatching { api.bell(devices[0], stop = false) }.exceptionOrNull() as ProtocolException
            assertEquals("BELL_COOLDOWN", cooldown.code)
            server.respond("""{"code":0}""")
            api.bell(devices[0], stop = true)
            val bells = List(3) { server.request() }
            assertEquals(listOf("/findDevice/portalBellReq", "/findDevice/portalBellReq", "/findDevice/portalStopBellReq"), bells.map { it.target })
            bells.forEach {
                assertEquals("noh-an00", it.headers["x-hw-model"])
                assertEquals("0", it.headers["x-hw-framework-type"])
                assertEquals("https://cloud.huawei.com", it.headers["Origin"])
                assertEquals("", it.json().text("cptList"))
            }
            server.respond("""{"code":990}""", "JSESSIONID=; Path=/; Max-Age=0")
            val expired = runCatching { api.heartbeat() }.exceptionOrNull() as ProtocolException
            assertEquals(Problem.REAUTH, expired.problem)
            assertFalse(PortalSession.valid(cookies.fields(url)))
            val heartbeat = server.request()
            assertTrue(heartbeat.target.startsWith("/heartbeatCheck?checkType=1&traceId="))
            assertNull(heartbeat.headers["Content-Type"])
        }
    }

    @Test fun findNetworkRequestsHaveSpecifiedHeadersAndBodies() = runBlocking {
        WireFixture().use { server ->
            val base = server.url("/nearby/findnetwork/v1/")
            val network = FindNetworkApi(
                server.wire("application/json; charset=UTF-8"),
                { NetworkIdentity("aaid", "d".repeat(64), "ELS-AN00", "fixture-token", language = "zh", osVersion = "") },
                base,
                now = { 1700000000123 }
            )
            val key = "11".repeat(32)
            val signing = "04" + "22".repeat(64)
            val nonce = "33".repeat(32)
            val entry = """{"qE":"$key","qA":"$signing","nonce":"$nonce","version":"""
            server.respond("""{"retCode":"0","data":{"pubKeys":[""" + entry + "\"9\"}," + entry + "\"10\"}]}}")
            server.respond("""{"retCode":"0","data":{"pairingMsg":"00c2","pairingTime":1700000000100,"prodId":"product","fid":"fid","displayName":"FreeClip 2"}}""")
            server.respond("""{"retCode":"0","data":{}}""")
            server.respond("""{"retCode":"50002003001","retMsg":"busy"}""")
            server.respond("""{"retCode":"0","data":{"bindTime":1700000000456}}""")
            server.respond("""{"retCode":"0","data":{}}""")
            server.respond("""{"retCode":"0","data":{}}""")
            server.respond("""{"retCode":"40302002010","retMsg":"not paired"}""")
            server.respond(
                """{"retCode":"0","data":{"devList":[{"sn":"sn-1","prodId":"FreeClip2","firmwareVersion":"5.0.0.1","devBasicInfo":{"sn":"sn-1","tagName":"My FreeClip 2","batteryLevel":"88","deviceType":"2"}}],"relationList":[{"deviceSn":"sn-1","deviceFid":"fid-1"}]}}"""
            )
            server.respond(
                """{"retCode":"0","data":{"devList":[{"sn":"fid-box","prodId":"ZAAS","bindTime":1700000000456},{"sn":"fid-left","prodId":"ZAAS","bindTime":1700000000456},{"sn":"fid-right","prodId":"ZAAS","bindTime":1700000000456}],"relationList":[]}}"""
            )
            server.respond("""{"retCode":"0","data":[]}""")
            val serverKey = network.keys("0")
            assertEquals("10", serverKey.version)
            assertEquals(65, serverKey.signing.size)
            val prep = network.prepare("session", serverKey.version, byteArrayOf(1, 2))
            assertArrayEquals("00c2".fromHex(), prep.message)
            assertEquals(1700000000100L, prep.timestamp)
            assertEquals("product", prep.productId)
            assertEquals("fid", prep.fid)
            assertEquals("FreeClip 2", prep.displayName)
            val c5 = ByteArray(80) { (it + 1).toByte() }
            network.complete("session", c5)
            assertEquals(1700000000456, network.end("session", 1700000000123))
            network.closePairing("session", 1700000000123, cancelled = true)
            network.closePairing("session", 1700000000123, cancelled = false)
            network.unpair("fid")
            val userDevices = network.userDevices()
            assertEquals(1, userDevices.size)
            assertEquals("fid-1", userDevices.single().device.id)
            assertEquals("sn-1", userDevices.single().device.sn)
            assertEquals("My FreeClip 2", userDevices.single().device.name)
            assertEquals(88, userDevices.single().device.locateResult.battery)
            val compositeDevices = network.userDevices()
            assertEquals(1, compositeDevices.size)
            assertEquals("HUAWEI FreeClip 2", compositeDevices.single().device.name)
            network.serialNumbers()

            val end = """{"sessionId":"session","bindTime":1700000000123,"event":0}"""
            val hex = c5.toHex().uppercase()
            val expected = linkedMapOf(
                "tag/findnetworkpubkey/list" to """{"version":"0"}""",
                "tag/pairing/preparation" to """{"sessionId":"session","pubVersion":"10","pairingMsg":"0102"}""",
                "tag/pairing/completion" to """{"sessionId":"session","pairingMsg":"$hex"}""",
                "tag/pairing/end" to end,
                "tag/unpairing" to """{"sn":"fid"}""",
                "tag/user/devlist" to "{}",
                "devicesync/user/snlist" to "{}"
            )
            for ((route, body) in expected) {
                repeat(
                    when (route) {
                        "tag/pairing/end" -> 4
                        "tag/user/devlist" -> 2
                        else -> 1
                    }
                ) { call ->
                    val request = server.request()
                    assertEquals("/nearby/findnetwork/v1/$route", request.target)
                    val expectedBody = if (route == "tag/pairing/end" && call >= 2) {
                        body.replace("\"event\":0", "\"event\":" + (call - 1))
                    } else {
                        body
                    }
                    assertEquals(wireJson.parseToJsonElement(expectedBody), request.json())
                    assertEquals("application/json; charset=UTF-8", request.headers["Content-Type"])
                    assertEquals("Bearer fixture-token", request.headers["Authorization"])
                    assertEquals("aaid", request.headers["aaid"])
                    assertEquals("d".repeat(64), request.headers["deviceId"])
                    assertEquals("1700000000", request.headers["timeStamp"])
                    assertTrue(request.headers["srcTranID"]!!.matches(Regex("[0-9a-f]{32}")))
                    assertEquals("zh", request.headers["language"])
                    assertEquals("ELS-AN00", request.headers["deviceType"])
                    assertEquals("61600330", request.headers["sdkVersion"])
                    assertEquals("", request.headers["osVersion"])
                    assertEquals("6.16.0.330", request.headers["version"])
                    assertNull(request.headers["FindNetworkVersion"])
                }
            }
        }
    }

    private fun WireFixture.base() = url("/").toString().removeSuffix("/")

    private fun WireFixture.login(jar: PortalCookies): CasLogin {
        val base = url("/")
        val endpoints = LoginEndpoints(base, base, base, base)
        return CasLogin(wire("application/json", jar, endpoints::allowed), jar, LoginThrottle(), endpoints)
    }

    private fun RecordedRequest.form() = body.split('&').filter { '=' in it }.associate {
        val pair = it.split('=', limit = 2)
        URLDecoder.decode(pair[0], Charsets.UTF_8) to URLDecoder.decode(pair[1], Charsets.UTF_8)
    }

    private fun RecordedRequest.json() = wireJson.parseToJsonElement(body).jsonObject

    private class RecordedRequest(val target: String, val headers: Headers, val body: String)
    private class Stub(val body: String, val status: HttpStatusCode, val headers: Headers)

    private class WireFixture : Closeable {
        private val replies = ArrayDeque<Stub>()
        private val requests = ArrayDeque<RecordedRequest>()
        private val clients = mutableListOf<KtorWire>()
        var requestCount = 0
            private set
        private val engine = MockEngine { request ->
            requests.addLast(RecordedRequest(request.url.encodedPathAndQuery, request.headers, request.body.toByteArray().decodeToString()))
            requestCount++
            val reply = replies.removeFirst()
            respond(reply.body, reply.status, reply.headers)
        }

        fun url(path: String) = Url("http://127.0.0.1:18765" + path)
        fun request() = requests.removeFirst()
        fun respond(body: String, vararg cookies: String) {
            val headers = HeadersBuilder().apply { cookies.forEach { append(HttpHeaders.SetCookie, it) } }.build()
            replies.addLast(Stub(body, HttpStatusCode.OK, headers))
        }
        fun redirect(location: String, status: HttpStatusCode = HttpStatusCode.Found, vararg cookies: String) {
            val headers = HeadersBuilder().apply {
                append(HttpHeaders.Location, location)
                cookies.forEach { append(HttpHeaders.SetCookie, it) }
            }.build()
            replies.addLast(Stub("", status, headers))
        }
        fun wire(mediaType: String, jar: PortalCookies? = null, redirects: ((Url) -> Boolean)? = null) = KtorWire(mediaType, jar, redirects, engine).also(clients::add)
        override fun close() {
            clients.forEach(KtorWire::close)
            engine.close()
        }
    }
}
