package dev.zxilly.freeclipfinder.network

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.protocol.AccountLoginFacts
import dev.zxilly.freeclipfinder.protocol.AccountLoginFlow
import dev.zxilly.freeclipfinder.protocol.AccountLoginOutcome
import dev.zxilly.freeclipfinder.protocol.fromHex
import dev.zxilly.freeclipfinder.protocol.hwIdAesGcmDecrypt
import dev.zxilly.freeclipfinder.protocol.hwIdAesGcmEncrypt
import dev.zxilly.freeclipfinder.protocol.obj
import dev.zxilly.freeclipfinder.protocol.required
import dev.zxilly.freeclipfinder.protocol.sha512AccountDigest
import dev.zxilly.freeclipfinder.protocol.text
import dev.zxilly.freeclipfinder.protocol.toUpperHex
import dev.zxilly.freeclipfinder.protocol.wireJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HeadersBuilder
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.security.KeyPair
import java.security.KeyPairGenerator
import javax.crypto.Cipher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountLoginContractTest {
    private val keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val publicKeyHex: String = keyPair.public.encoded.toUpperHex()
    private val serverTransferKey = "00112233445566778899AABBCCDDEEFF"

    @Test fun fullEncryptedLoginV3FlowMatchesOfficialHmsContract() = runBlocking {
        val requests = mutableListOf<Recorded>()
        val engine = MockEngine { request ->
            val body = request.body.toByteArray().decodeToString()
            requests += Recorded(request.url.toString(), request.url.encodedPath, request.headers[HttpHeaders.Authorization], request.headers[HttpHeaders.Cookie], body)
            when (request.url.encodedPath) {
                "/AccountServer/IUserInfoMng/getResource" -> {
                    assertNull(request.headers[HttpHeaders.Authorization])
                    assertTrue(request.url.encodedQuery.contains("ctrID="))
                    respond(resourceXml(publicKeyHex))
                }

                "/IdmClientApi/IDM/getUserSiteIdForLogin" -> {
                    assertNull(request.headers[HttpHeaders.Authorization])
                    val json = body.asJson()
                    assertEquals(sha512AccountDigest("13800138000"), json.text("phoneDigest"))
                    assertEquals("1", json.text("sceneID"))
                    assertEquals("2", json.text("accountType"))
                    respond(
                        """{"existAccountFlag":"1","siteID":1,"siteInfoList":[{"siteID":1,"cy":"86","rCY":"CN","nickName":"Alice","loginID":"138****8000","siteDomain":"hwid-drcn.platform.hicloud.com","oauthDomain":"oauth-login.platform.dbankcloud.com","homeZone":1}]}"""
                    )
                }

                "/IdmClientApi/v2/setTransferKey" -> {
                    assertNull(request.headers[HttpHeaders.Authorization])
                    assertNull(request.headers[HttpHeaders.Cookie])
                    val json = body.asJson()
                    assertEquals("1", json.text("clientType"))
                    assertEquals("1", json.text("sceneID"))
                    assertTrue(json.required("transferKeyID").startsWith("D-"))
                    val encTmp = json.required("transferKey")
                    assertEquals(encTmp, encTmp.uppercase())
                    val tmpKey = rsaDecrypt(encTmp)
                    val encServerKey = hwIdAesGcmEncrypt(serverTransferKey, tmpKey)
                    respond("""{"transferKeyID":"S-KEY-1","transferKey":"$encServerKey"}""")
                }

                "/IdmClientApi/IDM/loginV3" -> {
                    assertTrue(request.headers[HttpHeaders.Authorization].orEmpty().matches(Regex("[0-9]{13}")))
                    val json = body.asJson()
                    assertEquals("S-KEY-1", json.text("transferKeyID"))
                    assertEquals("008613800138000", hwIdAesGcmDecrypt(json.required("userAccount"), serverTransferKey))
                    assertEquals("secret-pass", hwIdAesGcmDecrypt(json.required("password"), serverTransferKey))
                    assertEquals(FACTS.uuid, hwIdAesGcmDecrypt(json.required("uuid"), serverTransferKey))
                    val deviceInfo = json.obj("deviceInfo")!!
                    assertEquals(FACTS.deviceId, hwIdAesGcmDecrypt(deviceInfo.required("deviceID"), serverTransferKey))
                    assertEquals(FACTS.uuid, hwIdAesGcmDecrypt(deviceInfo.required("uuid"), serverTransferKey))
                    val encSt = hwIdAesGcmEncrypt(BASE_ST, serverTransferKey)
                    respond("""{"userID":"900012345","serviceToken":"$encSt","siteDomain":"hwid-drcn.platform.hicloud.com","oauthDomain":"oauth-login.platform.dbankcloud.com","homeZone":1}""")
                }

                else -> error("Unexpected path ${request.url.encodedPath}")
            }
        }
        try {
            KtorWire("application/json; charset=UTF-8", null, null, engine).use { wire ->
                val flow = AccountLoginFlow(now = { 1700000000000L })
                val outcome = flow.login(wire, "secret-pass", FACTS)
                assertTrue(outcome is AccountLoginOutcome.SignedIn)
                val signedIn = (outcome as AccountLoginOutcome.SignedIn).login
                assertEquals(BASE_ST, signedIn.serviceToken)
                assertEquals("900012345", signedIn.userId)
                assertEquals("1", signedIn.siteId)
                assertEquals("hwid-drcn.platform.hicloud.com", signedIn.siteDomain)
                assertEquals("oauth-login.platform.dbankcloud.com", signedIn.oauthDomain)
            }
        } finally {
            engine.close()
        }
        assertEquals(
            listOf(
                "/AccountServer/IUserInfoMng/getResource",
                "/IdmClientApi/IDM/getUserSiteIdForLogin",
                "/IdmClientApi/v2/setTransferKey",
                "/IdmClientApi/IDM/loginV3"
            ),
            requests.map { it.path }
        )
    }

    @Test fun fallsBackToRsaUpperHexWhenSetTransferKeyFails() = runBlocking {
        val engine = MockEngine { request ->
            val body = request.body.toByteArray().decodeToString()
            when (request.url.encodedPath) {
                "/AccountServer/IUserInfoMng/getResource" -> respond(resourceXml(publicKeyHex))

                "/IdmClientApi/IDM/getUserSiteIdForLogin" -> respond("""{"existAccountFlag":"1","siteID":1,"siteInfoList":[{"siteID":1,"cy":"86"}]}""")

                "/IdmClientApi/v2/setTransferKey" -> respond("""{"errorCode":70001101}""", HttpStatusCode.InternalServerError)

                "/IdmClientApi/IDM/loginV3" -> {
                    val json = body.asJson()
                    assertNull(json.text("transferKeyID"))
                    assertEquals("008613800138000", json.required("userAccount"))
                    val encPass = json.required("password")
                    assertEquals(encPass, encPass.uppercase())
                    assertEquals("secret-pass", rsaDecrypt(encPass))
                    respond("""{"userID":"900012345","serviceToken":"$BASE_ST"}""")
                }

                else -> error("Unexpected path ${request.url.encodedPath}")
            }
        }
        try {
            KtorWire("application/json; charset=UTF-8", null, null, engine).use { wire ->
                val outcome = AccountLoginFlow(now = { 1700000000000L }).login(wire, "secret-pass", FACTS)
                assertEquals(BASE_ST, (outcome as AccountLoginOutcome.SignedIn).login.serviceToken)
            }
        } finally {
            engine.close()
        }
    }

    @Test fun twoStepSmsVerificationUsesGetSMSCodeV3AuthedWithMaskedPhoneAndSessionCookie() = runBlocking {
        var loginAttempts = 0
        val paths = mutableListOf<String>()
        val engine = MockEngine { request ->
            paths += request.url.encodedPath
            val body = request.body.toByteArray().decodeToString()
            when (request.url.encodedPath) {
                "/AccountServer/IUserInfoMng/getResource" -> respond(resourceXml(publicKeyHex))

                "/IdmClientApi/IDM/getUserSiteIdForLogin" -> respond("""{"existAccountFlag":"1","siteID":1,"siteInfoList":[{"siteID":1,"cy":"86"}]}""")

                "/IdmClientApi/v2/setTransferKey" -> {
                    val tmpKey = rsaDecrypt(body.asJson().required("transferKey"))
                    respond("""{"transferKeyID":"S-KEY-2","transferKey":"${hwIdAesGcmEncrypt(serverTransferKey, tmpKey)}"}""")
                }

                "/IdmClientApi/IDM/loginV3" -> {
                    loginAttempts++
                    val json = body.asJson()
                    if (loginAttempts == 1) {
                        val headers = HeadersBuilder().apply {
                            append(HttpHeaders.SetCookie, "HwID_RISK=risk-session-1; Path=/IdmClientApi/IDM; HttpOnly")
                        }.build()
                        val desc = """{"riskFlag":"1","authCodeSentList":[{"name":"trusted-device","accountType":"-2","sent":"0"},{"name":"138****8000","accountType":"6","sent":"0"}]}"""
                        respond("""{"errorCode":70002080,"errorDesc":${wireJson.encodeToString(desc)}}""", HttpStatusCode.InternalServerError, headers)
                    } else {
                        assertEquals("HwID_RISK=risk-session-1; SMS_COOKIE=sms-2", request.headers[HttpHeaders.Cookie])
                        assertEquals("6", json.text("verifyAccountType"))
                        assertEquals("654321", hwIdAesGcmDecrypt(json.required("twoStepVerifyCode"), serverTransferKey))
                        assertEquals("138****8000", hwIdAesGcmDecrypt(json.required("verifyUserAccount"), serverTransferKey))
                        val encSt = hwIdAesGcmEncrypt(BASE_ST, serverTransferKey)
                        respond("""{"userID":"900012345","serviceToken":"$encSt"}""")
                    }
                }

                "/IdmClientApi/IDM/getSMSCodeV3Authed" -> {
                    assertNull(request.headers[HttpHeaders.Authorization])
                    assertEquals("HwID_RISK=risk-session-1", request.headers[HttpHeaders.Cookie])
                    val json = body.asJson()
                    assertEquals("1", json.text("sceneID"))
                    assertEquals("138****8000", json.text("mobilePhone"))
                    assertEquals("008613800138000", json.text("userAccount"))
                    assertEquals("2", json.text("accountType"))
                    val headers = HeadersBuilder().apply {
                        append(HttpHeaders.SetCookie, "SMS_COOKIE=sms-2; Path=/IdmClientApi")
                    }.build()
                    respond("""{"errorCode":0}""", HttpStatusCode.OK, headers)
                }

                else -> error("Unexpected path ${request.url.encodedPath}")
            }
        }
        try {
            KtorWire("application/json; charset=UTF-8", null, null, engine).use { wire ->
                val flow = AccountLoginFlow(now = { 1700000000000L })
                val first = flow.login(wire, "secret-pass", FACTS)
                assertTrue(first is AccountLoginOutcome.VerificationRequired)
                val challenge = first as AccountLoginOutcome.VerificationRequired
                assertEquals("138****8000", challenge.selected.name)
                assertEquals("6", challenge.selected.accountType)
                assertEquals(1, challenge.channels.size)

                val second = flow.verify(wire, "secret-pass", "654321")
                assertTrue(second is AccountLoginOutcome.SignedIn)
                assertEquals(BASE_ST, (second as AccountLoginOutcome.SignedIn).login.serviceToken)
            }
        } finally {
            engine.close()
        }
        assertEquals(
            listOf(
                "/AccountServer/IUserInfoMng/getResource",
                "/IdmClientApi/IDM/getUserSiteIdForLogin",
                "/IdmClientApi/v2/setTransferKey",
                "/IdmClientApi/IDM/loginV3",
                "/IdmClientApi/IDM/getSMSCodeV3Authed",
                "/IdmClientApi/v2/setTransferKey",
                "/IdmClientApi/IDM/loginV3"
            ),
            paths
        )
    }

    @Test fun twoStepEmailVerificationForwardsRiskCookieAcrossPathsToAccountServer() = runBlocking {
        var loginAttempts = 0
        val engine = MockEngine { request ->
            val body = request.body.toByteArray().decodeToString()
            when (request.url.encodedPath) {
                "/AccountServer/IUserInfoMng/getResource" -> respond(resourceXml(publicKeyHex))

                "/IdmClientApi/IDM/getUserSiteIdForLogin" -> respond("""{"existAccountFlag":"1","siteID":1,"siteInfoList":[{"siteID":1}]}""")

                "/IdmClientApi/v2/setTransferKey" -> respond("""{"errorCode":70001101}""", HttpStatusCode.InternalServerError)

                "/IdmClientApi/IDM/loginV3" -> {
                    loginAttempts++
                    if (loginAttempts == 1) {
                        val headers = HeadersBuilder().apply {
                            append(HttpHeaders.SetCookie, "HwID_RISK=email-risk; Path=/IdmClientApi/IDM")
                        }.build()
                        val desc = """{"authCodeSentList":[{"name":"u***@example.com","accountType":"5","sent":"0"}]}"""
                        respond("""{"errorCode":70002080,"errorDesc":${wireJson.encodeToString(desc)}}""", HttpStatusCode.OK, headers)
                    } else {
                        val json = body.asJson()
                        assertEquals("HwID_RISK=email-risk", request.headers[HttpHeaders.Cookie])
                        assertEquals("5", json.text("verifyAccountType"))
                        assertEquals("u***@example.com", json.text("verifyUserAccount"))
                        assertEquals("112233", json.text("twoStepVerifyCode"))
                        respond("""{"userID":"900012345","serviceToken":"$BASE_ST"}""")
                    }
                }

                "/AccountServer/IUserInfoMng/getEMailCodeAfterAuth" -> {
                    assertNull(request.headers[HttpHeaders.Authorization])
                    assertEquals("HwID_RISK=email-risk", request.headers[HttpHeaders.Cookie])
                    assertTrue(body.contains("<email>u***@example.com</email>"))
                    assertTrue(body.contains("<emailReqType>6</emailReqType>"))
                    assertTrue(body.contains("<sceneID>1</sceneID>"))
                    respond("""<?xml version="1.0" encoding="UTF-8"?><GetEMailAuthCodeResp><result resultCode="0"/></GetEMailAuthCodeResp>""")
                }

                else -> error("Unexpected path ${request.url.encodedPath}")
            }
        }
        try {
            KtorWire("application/json; charset=UTF-8", null, null, engine).use { wire ->
                val emailFacts = AccountLoginFacts(
                    account = "user@example.com",
                    accountType = "1",
                    terminalType = FACTS.terminalType,
                    osVersion = FACTS.osVersion,
                    plmn = FACTS.plmn,
                    language = FACTS.language,
                    deviceId = FACTS.deviceId,
                    deviceType = FACTS.deviceType,
                    deviceAlias = FACTS.deviceAlias,
                    terminalCategory = FACTS.terminalCategory,
                    netType = FACTS.netType,
                    wifiSsid = FACTS.wifiSsid,
                    uuid = FACTS.uuid,
                    deviceSecure = FACTS.deviceSecure,
                    talkback = FACTS.talkback,
                    clientVersion = FACTS.clientVersion,
                    blackScreen = FACTS.blackScreen,
                    osBrand = FACTS.osBrand,
                    deviceBrand = FACTS.deviceBrand
                )
                val flow = AccountLoginFlow(now = { 1700000000000L })
                val challenge = flow.login(wire, "secret-pass", emailFacts) as AccountLoginOutcome.VerificationRequired
                assertTrue(challenge.selected.isEmail)
                val signedIn = flow.verify(wire, "secret-pass", "112233") as AccountLoginOutcome.SignedIn
                assertEquals(BASE_ST, signedIn.login.serviceToken)
            }
        } finally {
            engine.close()
        }
    }

    @Test fun alreadySentFactorSkipsInitialSmsAndSupportsExplicitResendAndMultiAccountSelection() = runBlocking {
        var smsCount = 0
        val engine = MockEngine { request ->
            val body = request.body.toByteArray().decodeToString()
            when (request.url.encodedPath) {
                "/AccountServer/IUserInfoMng/getResource" -> respond(resourceXml(publicKeyHex))

                "/IdmClientApi/IDM/getUserSiteIdForLogin" -> respond(
                    """{"existAccountFlag":"1","siteID":1,"siteInfoList":[{"siteID":1,"cy":"86","nickName":"Main","loginID":"anon-1"},{"siteID":1,"cy":"86","nickName":"Alt","loginID":"anon-2"}]}"""
                )

                "/IdmClientApi/v2/setTransferKey" -> respond("""{"errorCode":70001101}""", HttpStatusCode.InternalServerError)

                "/IdmClientApi/IDM/loginV3" -> {
                    val json = body.asJson()
                    assertEquals("anon-2", json.text("anonymousLoginID"))
                    if (json.text("twoStepVerifyCode") == null) {
                        val desc = """{"authCodeSentList":[{"name":"138****8000","accountType":"2","sent":"1"}]}"""
                        respond("""{"errorCode":70002080,"errorDesc":${wireJson.encodeToString(desc)}}""")
                    } else {
                        respond("""{"errorCode":70002039,"errorDesc":"wrong code"}""")
                    }
                }

                "/IdmClientApi/IDM/getSMSCodeV3Authed" -> {
                    smsCount++
                    respond("""{"errorCode":0}""")
                }

                else -> error("Unexpected path ${request.url.encodedPath}")
            }
        }
        try {
            KtorWire("application/json; charset=UTF-8", null, null, engine).use { wire ->
                val flow = AccountLoginFlow(now = { 1700000000000L })
                val choose = flow.login(wire, "secret-pass", FACTS) as AccountLoginOutcome.ChooseAccount
                assertEquals(2, choose.options.size)

                val challenge = flow.login(wire, "secret-pass", FACTS, choose.options[1]) as AccountLoginOutcome.VerificationRequired
                assertEquals(0, smsCount)
                assertTrue(challenge.selected.sent)

                flow.resendVerificationCode(wire)
                assertEquals(1, smsCount)

                val wrongCode = runCatching { flow.verify(wire, "secret-pass", "000000") }.exceptionOrNull() as ProtocolException
                assertEquals("70002039", wrongCode.code)
                assertEquals(Problem.VERIFICATION, wrongCode.problem)
            }
        } finally {
            engine.close()
        }
    }

    private fun rsaDecrypt(upperHex: String): String {
        val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        cipher.init(Cipher.DECRYPT_MODE, keyPair.private)
        return cipher.doFinal(upperHex.fromHex()).decodeToString()
    }

    private fun resourceXml(pubHex: String) = """<?xml version="1.0" encoding="UTF-8"?><GetResourceResp><ResourceContent>{&quot;public-key&quot;:&quot;$pubHex&quot;}</ResourceContent></GetResourceResp>"""

    private fun String.asJson(): JsonObject = wireJson.parseToJsonElement(this).jsonObject

    private class Recorded(
        val url: String,
        val path: String,
        val auth: String?,
        val cookie: String?,
        val body: String
    )

    private companion object {
        const val BASE_ST = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        val FACTS = AccountLoginFacts(
            account = "13800138000",
            accountType = "2",
            terminalType = "Pixel 9",
            osVersion = "15",
            plmn = "46000",
            language = "zh-CN",
            deviceId = "AABBCCDDEEFF00112233445566778899AABB",
            deviceType = "6",
            deviceAlias = "Pixel 9",
            terminalCategory = "-1",
            netType = "WIFI",
            wifiSsid = "",
            uuid = "AABBCCDDEEFF00112233445566778899AABB",
            deviceSecure = true,
            talkback = 0,
            clientVersion = "HwID_6.13.0.320",
            blackScreen = 0,
            osBrand = "ANDROID",
            deviceBrand = "GOOGLE"
        )
    }
}
