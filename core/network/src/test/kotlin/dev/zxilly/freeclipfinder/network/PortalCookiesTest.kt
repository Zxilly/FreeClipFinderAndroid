package dev.zxilly.freeclipfinder.network

import dev.zxilly.freeclipfinder.protocol.CookieRecord
import dev.zxilly.freeclipfinder.protocol.PortalSession
import io.ktor.http.Url
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalCookiesTest {
    @Test fun cookieAliasesAndScopedUpdates() {
        val cloud = Url("https://cloud.huawei.com/")
        val auth = Url("https://id1.cloud.huawei.com/")
        for (name in listOf("CSRFToken", "hicloud_csrf", "csrf_token")) {
            val records = PortalCookies.pasted("Cookie: JSESSIONID=s; $name=csrf==; USER_ID=user; ignored")
            val cookies = PortalCookies(records)
            assertTrue(PortalSession.valid(cookies.fields(cloud)))
            assertEquals("csrf==", PortalSession.csrf(cookies.fields(cloud)))
            assertTrue(cookies.fields(auth).isEmpty())
        }

        var persisted = emptyList<CookieRecord>()
        val jar = PortalCookies(onChange = { persisted = it })
        jar.absorb(cloud, listOf("hwwafsesid=initial; Path=/; Secure", "CSRFToken=first; Path=/", "USER_ID=u; Path=/", "aux=x; Path=/"))
        jar.absorb(
            cloud,
            listOf(
                "CSRFToken=replaced; Path=/",
                "hwwafsesid=; Path=/; Max-Age=0",
                "aux=; Path=/; Expires=Thu, 01 Jan 1970 00:00:00 GMT",
                "pathValue=x; Path=/findDevice"
            )
        )
        assertEquals("replaced", PortalCookies(persisted).fields(cloud)["CSRFToken"])
        assertFalse(PortalSession.valid(jar.fields(cloud)))
        assertFalse(jar.fields(cloud).containsKey("aux"))
        assertFalse(jar.fields(cloud).containsKey("pathValue"))
        assertEquals("x", jar.fields(Url("https://cloud.huawei.com/findDevice/locate"))["pathValue"])
    }

    @Test fun cookieRecordsLoadLegacyHeadersAndSortRequestsByPathLength() {
        val root = Url("https://cloud.huawei.com/")
        val child = Url("https://id1.cloud.huawei.com/findDevice/locate")
        val jar = PortalCookies(
            listOf(
                CookieRecord("cloud.huawei.com", "CSRFToken=global; domain=cloud.huawei.com; path=/; secure"),
                CookieRecord("cloud.huawei.com", "CSRFToken=narrow; domain=cloud.huawei.com; path=/findDevice; secure"),
                CookieRecord("cloud.huawei.com", "USER_ID=user; path=/; secure; httponly")
            )
        )
        assertEquals("CSRFToken=narrow; CSRFToken=global", jar.header(child))
        assertEquals("narrow", PortalSession.csrf(jar.fields(child)))
        assertEquals("CSRFToken=global; USER_ID=user", jar.header(root))
        assertEquals("global", PortalSession.csrf(jar.fields(Url("https://cloud.huawei.com/findDevices"))))
        jar.absorb(root, listOf("CSRFToken=invalid; Domain=other.example; Path=/"))
        val reloaded = PortalCookies(jar.records())
        assertEquals(jar.header(root), reloaded.header(root))
        assertEquals(jar.header(child), reloaded.header(child))
    }
}
