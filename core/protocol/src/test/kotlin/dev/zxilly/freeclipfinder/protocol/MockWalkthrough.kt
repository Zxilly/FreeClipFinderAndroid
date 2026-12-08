package dev.zxilly.freeclipfinder.protocol

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.path
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.jsonObject

object MockWalkthrough {
    @JvmStatic
    fun main(args: Array<String>) {
        val port = args.firstOrNull()?.toInt() ?: 18765
        val base = "http://127.0.0.1:$port"
        val server = embeddedServer(CIO, host = "127.0.0.1", port = port) {
            routing {
                route("/{...}") {
                    handle {
                        val request = call.request
                        val path = request.path()
                        val response = when (path) {
                            "/CAS/portal/login.html" -> response("Mock CAS")

                            "/CAS/IDM_W/ajaxHandler/common/getBaseSwitchInfo" -> response("""{"cookieVersion":"UP_CAS_6.26.2.100"}""")

                            "/CAS/IDM_W/ajaxHandler/login/getPageInfo" -> response("""{"pageToken":"mock-page","pageTokenKey":"mock-key"}""")

                            "/CAS/IDM_W/ajaxHandler/dev" -> {
                                val id = "a".repeat(84)
                                response("""{"sid":"$id"}""")
                            }

                            "/CAS/IDM_W/ajaxHandler/chkRisk" -> if (call.receiveText().contains("operType=12")) {
                                response("""{"siteInfoList":[{"loginID":"Mock account A","siteID":"1"},{"loginID":"Mock account B","siteID":"2"}]}""")
                            } else {
                                response("""{"errorCode":"0"}""")
                            }

                            "/CAS/IDM_W/ajaxHandler/remoteLogin" -> response("""{"callbackURL":"$base/callback?ticket=mock-cas"}""")

                            "/callback" -> response("CAS landed")

                            "/oauth2/ajax/getLoginWay" -> response("""{"signatureInfo":{"signature":"mock-signature"},"loginInteractInfo":{"cas":{"casLoginRedirectUrl":"$base/oauth-ticket?ticket=mock-oauth"}}}""")

                            "/oauth-ticket" -> response("OAuth ticket")

                            "/oauth2/ajax/login" -> response("""{"code":"mock-code"}""")

                            "/homeTransit" -> response(
                                "OAuth landed",
                                "JSESSIONID=mock-session; Path=/",
                                "token=mock-token; Path=/",
                                "loginID=mock-account; Path=/",
                                "siteID=1; Path=/"
                            )

                            "/home" -> response("Mock home", "CSRFToken=mock-csrf; Path=/", "USER_ID=mock-user; Path=/")

                            "/findDevice/getMobileDeviceList" -> if (call.json().text("tabLocation") == "1") {
                                response("""{"code":0,"deviceList":[{"deviceId":"tag","deviceName":"Travel tag","model":"Tag","deviceType":5,"capability":["bell"]}]}""")
                            } else {
                                response(DEVICES)
                            }

                            "/findDevice/getShareGrantInfo" -> response("""{"code":0,"shareGrantInfoList":[{"senderUserId":"mock-relative","deviceList":[{"deviceId":"family","deviceName":"Family watch","model":"Watch","deviceType":6,"deviceTypeName":"Watch","capability":["bell"]}]}]}""")

                            "/findDevice/locate", "/findDevice/portalBellReq", "/findDevice/portalStopBellReq", "/heartbeatCheck" -> response("""{"code":0}""")

                            "/findDevice/queryLocateResult" -> if (call.json().text("sequence") == "0") response("""{"code":1}""") else response(LOCATION)

                            else -> FixtureResponse("""{"code":404,"info":"Fixture route unavailable"}""", emptyList(), HttpStatusCode.NotFound)
                        }
                        for (cookie in response.cookies) call.response.headers.append(HttpHeaders.SetCookie, cookie)
                        call.respondText(response.body, status = response.status)
                    }
                }
            }
        }
        println("FreeClip Finder mock service listening at $base")
        server.start(wait = true)
    }

    private suspend fun ApplicationCall.json() = wireJson.parseToJsonElement(receiveText()).jsonObject

    private class FixtureResponse(val body: String, val cookies: List<String>, val status: HttpStatusCode)

    private fun response(body: String, vararg cookies: String) = FixtureResponse(body, cookies.toList(), HttpStatusCode.OK)

    private const val DEVICES = """{"code":0,"deviceList":[{"deviceId":"earbud","deviceName":"FreeClip 2","model":"FreeClip 2","romVersion":"1.0.0.134","deviceSn":"MOCK-FREECLIP","deviceType":3,"perDeviceType":"1","capability":["bell"],"locateResult":{"exeResult":"900","cptLocateInfoList":[{"cptList":"0","batteryStatus":{"percentage":74,"isCharging":"0"}},{"cptList":"1","batteryStatus":{"percentage":91,"isCharging":"1"}},{"cptList":"2","batteryStatus":{"percentage":87,"isCharging":"0"}}]}}]}"""
    private const val LOCATION = """{"code":0,"exeResult":"900","cptLocateInfoList":[{"cptList":"0","batteryStatus":{"percentage":74,"isCharging":"0"},"coordinateInfoList":[{"latitude":39.908823,"longitude":116.39747,"sysType":"1","accuracy":12,"time":1700000000000}]}]}"""
}
