package dev.zxilly.freeclipfinder.data

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.network.PortalCookies
import dev.zxilly.freeclipfinder.protocol.AccountAccessToken
import dev.zxilly.freeclipfinder.protocol.RefreshedServiceToken
import dev.zxilly.freeclipfinder.protocol.StAuthDevice
import io.ktor.http.Url
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountTokensTest {
    @Test fun reusesAtOnlyForFiveMinutes() = runBlocking {
        val fixture = Fixture()
        assertEquals("at-1", fixture.at())
        fixture.now = 299_999
        assertEquals("at-1", fixture.at())
        fixture.now = 300_000
        assertEquals("at-2", fixture.at())
        assertTrue(fixture.saved.isEmpty())
    }

    @Test fun honorsTheTenMinuteExpiryMarginBeforeTheFiveMinuteCap() = runBlocking {
        val fixture = Fixture(expiresIn = 610)
        assertEquals("at-1", fixture.at())
        fixture.now = 9_999
        assertEquals("at-1", fixture.at())
        fixture.now = 10_000
        assertEquals("at-2", fixture.at())
    }

    @Test fun refreshPersistsTheNewStBeforeExchangingItOnce() = runBlocking {
        val fixture = Fixture(rejectOriginal = true)
        assertEquals("at-2", fixture.at())
        assertEquals(listOf(BASE_ST, RENEWED_ST), fixture.exchanged)
        assertEquals(listOf(RENEWED_ST), fixture.saved)
        assertEquals(1, fixture.refreshes)
        assertEquals("at-2", fixture.at())
    }

    @Test fun refusesToSaveARefreshForAnotherAccount() = runBlocking {
        val fixture = Fixture(rejectOriginal = true, refreshedUser = "other")
        val failure = runCatching { fixture.at() }.exceptionOrNull() as ProtocolException
        assertEquals("ST_OWNER", failure.code)
        assertEquals(listOf(BASE_ST), fixture.exchanged)
        assertTrue(fixture.saved.isEmpty())
    }

    @Test fun changingOrClearingStInvalidatesTheCachedAt() = runBlocking {
        val fixture = Fixture()
        assertEquals("at-1", fixture.at())
        fixture.tokens.set(RENEWED_ST)
        assertEquals("at-2", fixture.at())
        fixture.tokens.set(null)
        val failure = runCatching { fixture.at() }.exceptionOrNull() as ProtocolException
        assertEquals("TOKEN_REQUIRED", failure.code)
        assertEquals(listOf(BASE_ST, RENEWED_ST), fixture.exchanged)
    }

    @Test fun browserCookieImportSavesTheTokenOnlyForAValidPortalSession() {
        val fixture = Fixture(base = null)
        val portal = Url("https://cloud.huawei.com/")
        fun capture(raw: String) {
            fixture.tokens.capturePortalToken(PortalCookies(PortalCookies.pasted(raw, portal)).fields(portal))
        }
        capture("userId=owner; JSESSIONID=session; token=$BASE_ST")
        capture("userId=owner; CSRFToken=csrf; JSESSIONID=session; token=short")
        capture("userId=owner; CSRFToken=csrf; JSESSIONID=session")
        assertFalse(fixture.tokens.available())
        assertNull(fixture.baseSt)

        capture("userId=owner; CSRFToken=csrf; JSESSIONID=session; token=$BASE_ST")
        assertTrue(fixture.tokens.available())
        assertEquals(listOf(BASE_ST), fixture.saved)
        assertTrue(fixture.exchanged.isEmpty())
    }

    @Test fun optionalBrowserStSaveFailureDoesNotFailLogin() {
        val fixture = Fixture(base = null, failSave = true)
        fixture.tokens.capturePortalToken(mapOf("USER_ID" to "owner", "CSRFToken" to "csrf", "JSESSIONID" to "session", "token" to BASE_ST))
        assertFalse(fixture.tokens.available())
    }

    private class Fixture(
        base: String? = BASE_ST,
        expiresIn: Long = 3600,
        rejectOriginal: Boolean = false,
        refreshedUser: String = OWNER,
        failSave: Boolean = false
    ) {
        var now = 0L
        var baseSt = base
        val saved = mutableListOf<String?>()
        val exchanged = mutableListOf<String>()
        var refreshes = 0
        val tokens = AccountTokens(
            load = { baseSt },
            save = {
                if (failSave) throw IOException("fixture unavailable")
                saved += it
                baseSt = it
            },
            exchange = { request ->
                assertEquals(DEVICE.uuid, request.uuid)
                assertEquals(DEVICE.deviceId, request.deviceId)
                assertEquals(DEVICE.deviceType, request.deviceType)
                assertEquals("1", request.siteId)
                exchanged += request.baseSt
                if (rejectOriginal && request.baseSt == BASE_ST) throw ProtocolException("invalid_grant", Problem.TOKEN)
                if (rejectOriginal) assertEquals(request.baseSt, baseSt)
                AccountAccessToken("at-" + exchanged.size, expiresIn, null, null, null, null)
            },
            refresh = { st, device, _ ->
                assertEquals(BASE_ST, st)
                assertEquals(DEVICE, device)
                refreshes++
                RefreshedServiceToken(RENEWED_ST, refreshedUser, null, null)
            },
            monotonicMillis = { now }
        )

        suspend fun at() = tokens.accessToken(OWNER, "1", DEVICE)
    }

    private companion object {
        const val OWNER = "owner"
        const val BASE_ST = "fixture-webview-st-with-padding=="
        const val RENEWED_ST = "renewed-service-token-fixture"
        val DEVICE = StAuthDevice("fixture-uuid", "fixture-uuid", "9", "fixture model", true)
    }
}
