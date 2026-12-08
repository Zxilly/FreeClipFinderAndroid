package dev.zxilly.freeclipfinder.ui.login

import dev.zxilly.freeclipfinder.protocol.LoginEndpoints
import dev.zxilly.freeclipfinder.protocol.PortalSession
import io.ktor.http.Url
import java.net.URI

internal object BrowserLoginPolicy {
    const val PORTAL_PAGE = "https://cloud.huawei.com/webFindPhone.html"
    private val endpoints = LoginEndpoints()
    val portalHost = endpoints.portal.host

    fun allows(address: String): Boolean {
        val uri = runCatching { URI(address) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            uri.host == null || uri.rawUserInfo != null || (uri.port != -1 && uri.port != 443)
        ) {
            return false
        }
        return runCatching { endpoints.allowed(Url(address)) }.getOrDefault(false)
    }

    fun importable(cookie: String): String? {
        val fields = buildMap {
            for (entry in cookie.split(';')) {
                val name = entry.substringBefore('=').trim()
                if ('=' in entry && name.isNotEmpty()) putIfAbsent(name, entry.substringAfter('=').trim())
            }
        }
        if (!PortalSession.valid(fields)) return null
        // Chromium orders narrower cookies first. Keep that value when importing into the portal jar.
        return fields.entries.joinToString("; ") { (name, value) -> name + "=" + value }
    }
}
