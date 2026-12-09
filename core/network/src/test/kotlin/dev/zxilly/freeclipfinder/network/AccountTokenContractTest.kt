package dev.zxilly.freeclipfinder.network

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.protocol.StAuthDevice
import dev.zxilly.freeclipfinder.protocol.deriveServiceToken
import dev.zxilly.freeclipfinder.protocol.silentToken
import dev.zxilly.freeclipfinder.protocol.stAuth
import dev.zxilly.freeclipfinder.protocol.wireJson
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.parseQueryString
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountTokenContractTest {
    @Test fun sendsRawBaseStForHmsCorePackageFirstAndParsesTheOAuthResponse() = runBlocking {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals(
                "https://oauth-login.platform.dbankcloud.com/oauth2/v3/silent_token?client_id=10132067&sdkVersion=61300300",
                request.url.toString()
            )
            assertEquals("application/x-www-form-urlencoded", request.headers[HttpHeaders.ContentType])
            assertNull(request.headers[HttpHeaders.Cookie])
            val form = parseQueryString(request.body.toByteArray().decodeToString(), decode = true)
            val expected = mapOf(
                "grant_type" to "service_token",
                "service_token" to BASE_ST,
                "scope" to "openid https://www.huawei.com/auth/account/base.profile https://www.huawei.com/auth/account/country",
                "device_type" to "6",
                "package_name" to "com.huawei.hwid",
                "siteId" to "1",
                "device_id" to UUID,
                "uuid" to UUID,
                "need_code" to "true",
                "app_version" to "6.13.0.320",
                "client_id" to "10132067",
                "supportAlg" to "RS256"
            )
            assertEquals(expected.mapValues { listOf(it.value) }, form.entries().associate { it.key to it.value })
            respond("""{"access_token":"fixture-at","id_token":"fixture-id","open_id":"fixture-open","union_id":"fixture-union","expire_in":3600,"scope":"openid"}""")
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

    @Test fun keepsNumericGatewayErrorAndSubError() = runBlocking {
        val engine = MockEngine {
            respond("""{"error":1203,"sub_error":57060,"error_description":"secret $BASE_ST"}""", HttpStatusCode.BadRequest)
        }
        try {
            KtorWire("application/json", null, null, engine).use { wire ->
                val failure = runCatching { silentToken(wire, BASE_ST, UUID) }.exceptionOrNull() as ProtocolException
                assertEquals("1203/57060", failure.code)
                assertNull(failure.detail)
            }
        } finally {
            engine.close()
        }
    }

    @Test fun triesRawPackagesThenDerivedPackagesWhenGatewayRejects() = runBlocking {
        val attempts = mutableListOf<Pair<String, String>>()
        val engine = MockEngine { request ->
            val form = parseQueryString(request.body.toByteArray().decodeToString(), decode = true)
            val pkg = form["package_name"].orEmpty()
            val st = form["service_token"].orEmpty()
            attempts += pkg to st
            if (pkg == "com.huawei.hms.findnetwork" && st == deriveServiceToken(BASE_ST, pkg)) {
                respond("""{"access_token":"fixture-at","expire_in":3600}""")
            } else {
                respond("""{"error":1101,"sub_error":20159}""", HttpStatusCode.BadRequest)
            }
        }
        try {
            KtorWire("application/json", null, null, engine).use { wire ->
                assertEquals("fixture-at", silentToken(wire, BASE_ST, UUID).accessToken)
            }
        } finally {
            engine.close()
        }
        assertEquals(
            listOf(
                "com.huawei.hwid" to BASE_ST,
                "com.huawei.hms" to BASE_ST,
                "com.huawei.hms.findnetwork" to deriveServiceToken(BASE_ST, "com.huawei.hms.findnetwork")!!
            ),
            attempts
        )
    }

    @Test fun keepsTryingPackagesAfterAStaleServiceToken() = runBlocking {
        val attempts = mutableListOf<String>()
        val engine = MockEngine { request ->
            val form = parseQueryString(request.body.toByteArray().decodeToString(), decode = true)
            val pkg = form["package_name"].orEmpty()
            val derived = form["service_token"] != BASE_ST
            attempts += "$pkg:${if (derived) "derived" else "raw"}"
            if (pkg == "com.huawei.hms" && !derived) {
                respond("""{"access_token":"fixture-at","expire_in":3600}""")
            } else {
                respond("""{"error":1202,"sub_error":20117}""", HttpStatusCode.BadRequest)
            }
        }
        try {
            KtorWire("application/json", null, null, engine).use { wire ->
                assertEquals("fixture-at", silentToken(wire, BASE_ST, UUID).accessToken)
            }
        } finally {
            engine.close()
        }
        assertEquals(listOf("com.huawei.hwid:raw", "com.huawei.hms:raw"), attempts)
    }

    @Test fun sendsStAuthWithoutCookieAndKeepsBaseStWhenResponseOmitsReplacement() = runBlocking {
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("hwid-drcn.platform.hicloud.com", request.url.host)
            assertEquals("/IdmClientApi/IDM/stAuth", request.url.encodedPath)
            assertTrue(request.url.encodedQuery.contains("Version=69261"))
            assertTrue(request.url.encodedQuery.contains("ctrID="))
            assertEquals("application/json; charset=UTF-8", request.headers[HttpHeaders.ContentType])
            assertNull(request.headers[HttpHeaders.Cookie])
            assertTrue(request.headers[HttpHeaders.Authorization].orEmpty().matches(Regex("[0-9]{13}")))
            val expected = """{"version":"69261","serviceToken":"$BASE_ST","appID":"com.huawei.hms","deviceInfo":{"deviceID":"$UUID","deviceType":"6","terminalType":"fixture model","netType":"WIFI","uuid":"$UUID"},"reqClientType":"7","loginChannel":"7000000","deviceSecure":"0","uuid":"$UUID","chkAcctChange":"0","isGetAccount":"0","isGetAgrVers":0}"""
            assertEquals(wireJson.parseToJsonElement(expected), wireJson.parseToJsonElement(request.body.toByteArray().decodeToString()))
            respond("""{"userID":"fixture-owner","siteDomain":"hwid-drcn.platform.hicloud.com","oauthDomain":"oauth-login.platform.dbankcloud.com"}""")
        }
        try {
            KtorWire("application/json; charset=UTF-8", null, null, engine).use { wire ->
                val result = stAuth(wire, BASE_ST, StAuthDevice(UUID, UUID, "6", "fixture model", false, netType = "WIFI"))
                assertEquals(BASE_ST, result.serviceToken)
                assertEquals("fixture-owner", result.userId)
                assertEquals("hwid-drcn.platform.hicloud.com", result.siteDomain)
                assertEquals("oauth-login.platform.dbankcloud.com", result.oauthDomain)
            }
        } finally {
            engine.close()
        }
    }

    @Test fun mapsExpiredServiceTokenInStAuthToReauth() = runBlocking {
        val engine = MockEngine {
            respond("""{"errorCode":70002016,"errorDesc":"serviceToken expired"}""")
        }
        try {
            KtorWire("application/json; charset=UTF-8", null, null, engine).use { wire ->
                val failure = runCatching {
                    stAuth(wire, BASE_ST, StAuthDevice(UUID, UUID, "6", "fixture model", false))
                }.exceptionOrNull() as ProtocolException
                assertEquals("70002016", failure.code)
                assertEquals(Problem.REAUTH, failure.problem)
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
