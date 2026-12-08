package dev.zxilly.freeclipfinder.ui.login

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserLoginPolicyTest {
    @Test
    fun permitsOnlyExplicitHttpsOrigins() {
        listOf(
            BrowserLoginPolicy.PORTAL_PAGE,
            "https://id1.cloud.huawei.com/CAS/portal/login.html",
            "https://oauth-login.cloud.huawei.com/",
            "https://oauth-login1.cloud.huawei.com:443/"
        ).forEach { assertTrue(it, BrowserLoginPolicy.allows(it)) }
        listOf(
            "http://cloud.huawei.com/",
            "https://cloud.huawei.com:444/",
            "https://cloud.huawei.com.attacker.test/",
            "https://tester@cloud.huawei.com/",
            "https://@cloud.huawei.com/",
            "https://attacker.test@cloud.huawei.com/",
            "https://cloud.huawei.com@attacker.test/",
            "https://cloud.huawei.com\\@attacker.test/",
            "intent://cloud.huawei.com/",
            "file:///android_asset/login.html",
            "//cloud.huawei.com/webFindPhone.html"
        ).forEach { assertFalse(it, BrowserLoginPolicy.allows(it)) }
    }

    @Test
    fun requiresUserSessionAndAnAcceptedCsrfCookie() {
        for (csrf in listOf("CSRFToken", "hicloud_csrf", "csrf_token")) {
            assertNotNull(BrowserLoginPolicy.importable("USER_ID=user; hwwafsesid=session; $csrf=token=="))
            assertNotNull(BrowserLoginPolicy.importable("$csrf=token; JSESSIONID=session; USER_ID=user"))
        }
        assertNull(BrowserLoginPolicy.importable("USER_ID=user; CSRFToken=token"))
        assertNull(BrowserLoginPolicy.importable("USER_ID=user; JSESSIONID=session"))
        assertNull(BrowserLoginPolicy.importable("CSRFToken=token; JSESSIONID=session"))
        assertNull(BrowserLoginPolicy.importable("USER_ID=; USER_ID=second; CSRFToken=token; JSESSIONID=session"))
    }

    @Test
    fun acceptsTheCamelCaseUserIdCookieSetByTheRealPortal() {
        // The production portal session names the account cookie "userId" with
        // a lowercase d; it must be as importable as USER_ID.
        val harvested = "userId=17572693170; CSRFToken=token==; JSESSIONID=session; token=t; siteID=1; loginID=acc"
        assertEquals(
            "userId=17572693170; CSRFToken=token==; JSESSIONID=session; token=t; siteID=1; loginID=acc",
            BrowserLoginPolicy.importable(harvested)
        )
    }

    @Test
    fun importKeepsTheFirstValueAndEmbeddedEquals() {
        assertEquals(
            "USER_ID=current; CSRFToken=csrf==; JSESSIONID=session",
            BrowserLoginPolicy.importable("USER_ID=current; USER_ID=older; CSRFToken=csrf==; JSESSIONID=session")
        )
    }
}
