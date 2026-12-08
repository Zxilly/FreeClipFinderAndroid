package dev.zxilly.freeclipfinder.network

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.protocol.StAuthDevice
import dev.zxilly.freeclipfinder.protocol.silentToken
import dev.zxilly.freeclipfinder.protocol.stAuth
import dev.zxilly.freeclipfinder.protocol.wireJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.parseQueryString
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountTokenContractTest {
    @Test fun sendsTheFormAndParsesTheOAuthResponse() = runBlocking {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("https://oauth-login.platform.dbankcloud.com/oauth2/v3/silent_token?client_id=10132067&sdkVersion=61300300", request.url.toString())
            assertEquals("application/x-www-form-urlencoded", request.headers[HttpHeaders.ContentType])
            assertNull(request.headers[HttpHeaders.Cookie])
            val form = parseQueryString(request.body.toByteArray().decodeToString(), decode = true)
            val expected = mapOf(
                "grant_type" to "service_token",
                "service_token" to "0123456789ABCDEFGHIJad348219b2e5efaebd220aa18fa870cea9dbcb989c7ba8db3b59121ee59cb787",
                "scope" to "openid",
                "device_type" to "9",
                "package_name" to "com.huawei.hms.findnetwork",
                "siteId" to "1",
                "device_id" to UUID,
                "uuid" to UUID,
                "need_code" to "true",
                "app_version" to "6.13.0.320",
                "client_id" to "10132067",
                "supportAlg" to "RS256"
            )
            assertEquals(expected.mapValues { listOf(it.value) }, form.entries().associate { it.key to it.value })
            respond("""{"access_token":"fixture-at","id_token":"fixture-id","open_id":"fixture-open","union_id":"fixture-union","expires_in":3600,"scope":"openid"}""")
        }
        try {
            KtorWire("application/json", null, null, engine).use { wire ->
                val result = silentToken(wire, BASE_ST, UUID)
                assertEquals("fixture-at", result.accessToken)
                assertEquals(3600L, result.expiresIn)
                assertEquals("fixture-id", result.idToken)
                assertEquals("fixture-open", result.openId)
                assertEquals("fixture-union", result.unionId)
                assertEquals("openid", result.scope)
            }
        } finally {
            engine.close()
        }
    }

    @Test fun reportsTheOAuthErrorWithoutEchoingSecrets() = runBlocking {
        val engine = MockEngine {
            respond("""{"error":"invalid_grant","error_description":"rejected $BASE_ST"}""", HttpStatusCode.BadRequest)
        }
        try {
            KtorWire("application/json", null, null, engine).use { wire ->
                val failure = runCatching { silentToken(wire, BASE_ST, UUID) }.exceptionOrNull() as ProtocolException
                assertEquals("invalid_grant", failure.code)
                assertEquals(Problem.TOKEN, failure.problem)
                assertNull(failure.detail)
            }
        } finally {
            engine.close()
        }
    }

    @Test fun sendsPlainRefreshWithOnlyTheDestinationCookieAndParsesTheNewSt() = runBlocking {
        val endpoint = Url("https://hwid-drcn.platform.hicloud.com/IdmClientApi/IDM/stAuth")
        val cookies = PortalCookies(
            PortalCookies.pasted("JSESSIONID=fixture-portal") + PortalCookies.pasted("JSESSIONID=fixture-idm", endpoint)
        )
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals(endpoint, request.url)
            assertEquals("application/json", request.headers[HttpHeaders.ContentType])
            assertEquals("JSESSIONID=fixture-idm", request.headers[HttpHeaders.Cookie])
            val expected = """{"version":69261,"serviceToken":"$BASE_ST","appID":"com.huawei.hwid","deviceInfo":{"deviceID":"$UUID","deviceType":"9","terminalType":"fixture model","netType":"WIFI"},"reqClientType":"7","loginChannel":"7000001","deviceSecure":"0","uuid":"$UUID","chkAcctChange":"0","isGetAccount":"0","isGetAgrVers":0}"""
            assertEquals(wireJson.parseToJsonElement(expected), wireJson.parseToJsonElement(request.body.toByteArray().decodeToString()))
            respond("""{"serviceToken":"renewed-fixture-service-token","userID":"fixture-owner","siteDomain":"fixture-site","oauthDomain":"fixture-oauth"}""")
        }
        try {
            KtorWire("application/json", cookies, null, engine).use { wire ->
                val result = stAuth(wire, BASE_ST, StAuthDevice(UUID, UUID, "9", "fixture model", false, netType = "WIFI"))
                assertEquals("renewed-fixture-service-token", result.serviceToken)
                assertEquals("fixture-owner", result.userId)
                assertEquals("fixture-site", result.siteDomain)
                assertEquals("fixture-oauth", result.oauthDomain)
            }
        } finally {
            engine.close()
        }
    }

    private companion object {
        const val UUID = "123e4567-e89b-12d3-a456-426614174000"
        const val BASE_ST = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    }
}
