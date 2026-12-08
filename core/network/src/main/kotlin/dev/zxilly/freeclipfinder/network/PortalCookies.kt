package dev.zxilly.freeclipfinder.network

import dev.zxilly.freeclipfinder.protocol.CookieRecord
import dev.zxilly.freeclipfinder.protocol.PortalApi
import dev.zxilly.freeclipfinder.protocol.PortalSession
import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.encodedPath
import io.ktor.http.parseServerSetCookieHeader
import io.ktor.http.renderCookieHeader
import io.ktor.http.renderSetCookieHeader
import io.ktor.util.date.GMTDate
import java.net.IDN

class PortalCookies(
    records: List<CookieRecord> = emptyList(),
    private val onChange: (List<CookieRecord>) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis
) : PortalSession {
    private val cookies = LinkedHashMap<Triple<String, String, String>, ScopedCookie>()

    init {
        load(records, clock())
    }

    @Synchronized
    fun absorb(url: Url, setCookie: List<String>) {
        if (setCookie.isEmpty()) return
        val previous = LinkedHashMap(cookies)
        val now = clock()
        cookies.values.removeIf { it.expiresAt <= now }
        for (header in setCookie) {
            val item = parse(url, header, now) ?: continue
            if (item.expiresAt <= now) cookies.remove(item.id) else cookies[item.id] = item
        }
        if (previous != cookies) persistOrRestore(previous)
    }

    @Synchronized
    fun replace(records: List<CookieRecord>) {
        val previous = LinkedHashMap(cookies)
        cookies.clear()
        load(records, clock())
        persistOrRestore(previous)
    }

    @Synchronized
    override fun records(): List<CookieRecord> = cookies.values.filter { it.expiresAt > clock() }.map(ScopedCookie::record)

    override fun fields(url: Url): Map<String, String> = buildMap {
        for (item in matching(url)) putIfAbsent(item.cookie.name, item.cookie.value)
    }

    internal fun header(url: Url): String? = matching(url).takeIf { it.isNotEmpty() }
        ?.joinToString("; ") { renderCookieHeader(it.cookie) }

    @Synchronized
    private fun matching(url: Url): List<ScopedCookie> = cookies.values.filter { it.expiresAt > clock() && it.matches(url) }.sortedByDescending { it.path.length }

    private fun load(records: List<CookieRecord>, now: Long) {
        for (record in records) {
            val url = URLBuilder(protocol = URLProtocol.HTTPS, host = record.host).build()
            val item = parse(url, record.header, now) ?: continue
            if (item.expiresAt > now) cookies[item.id] = item
        }
    }

    private fun persistOrRestore(previous: Map<Triple<String, String, String>, ScopedCookie>) {
        try {
            onChange(records())
        } catch (error: Exception) {
            cookies.clear()
            cookies.putAll(previous)
            throw error
        }
    }

    private data class ScopedCookie(val cookie: Cookie, val host: String, val path: String, val expiresAt: Long) {
        val id get() = Triple(cookie.name, host, path)

        fun matches(url: Url): Boolean {
            if (cookie.domain == null && !host.equals(url.host, ignoreCase = true)) return false
            if (cookie.domain != null && !domainMatches(url.host, host)) return false
            if (cookie.secure && url.protocol != URLProtocol.HTTPS) return false
            val requestPath = url.encodedPath.ifEmpty { "/" }
            return requestPath == path || (requestPath.startsWith(path) && (path.endsWith("/") || requestPath.getOrNull(path.length) == '/'))
        }

        fun record() = CookieRecord(
            host,
            renderSetCookieHeader(
                name = cookie.name, value = cookie.value, encoding = CookieEncoding.RAW,
                expires = if (expiresAt == Long.MAX_VALUE) null else GMTDate(expiresAt),
                domain = cookie.domain, path = path, secure = cookie.secure, httpOnly = cookie.httpOnly, includeEncoding = false
            )
        )
    }

    companion object {
        private const val MAX_COOKIE_DATE = 253402300799999L

        fun pasted(raw: String, url: Url = Url(PortalApi.BASE)): List<CookieRecord> = raw.trim().replaceFirst(Regex("^Cookie:\\s*", RegexOption.IGNORE_CASE), "")
            .split(';', '\n', '\r').mapNotNull { pair ->
                val line = pair.trim() + if (url.protocol == URLProtocol.HTTPS) "; Path=/; Secure" else "; Path=/"
                parse(url, line, 0)?.record()
            }

        private fun parse(url: Url, header: String, now: Long): ScopedCookie? {
            val first = header.substringBefore(';')
            val separator = first.indexOf('=')
            if (separator < 1) return null
            val name = first.substring(0, separator).trim()
            val value = first.substring(separator + 1).trim()
            if (name.isEmpty() || (name + value).any { it !in ' '..'~' }) return null
            val parsed = runCatching { parseServerSetCookieHeader(header) }.getOrNull() ?: return null
            if (parsed.name != name) return null
            val domain = parsed.domain?.trim()?.let { raw ->
                if (raw.endsWith(".")) {
                    null
                } else {
                    runCatching { IDN.toASCII(raw.removePrefix("."), IDN.USE_STD3_ASCII_RULES).lowercase() }
                        .getOrNull()?.takeIf(String::isNotEmpty)
                }
            }
            if (domain != null && !domainMatches(url.host, domain)) return null
            val path = parsed.path?.takeIf { it.startsWith("/") }
                ?: url.encodedPath.substringBeforeLast('/', "").ifEmpty { "/" }
            val age = parsed.maxAge
            val expiry = when {
                age == null -> parsed.expires?.timestamp ?: Long.MAX_VALUE
                age <= 0 -> Long.MIN_VALUE
                else -> (now + age.toLong() * 1000).coerceAtMost(MAX_COOKIE_DATE)
            }
            return ScopedCookie(
                Cookie(
                    name,
                    value,
                    CookieEncoding.RAW,
                    domain = domain,
                    path = path,
                    secure = parsed.secure,
                    httpOnly = parsed.httpOnly
                ),
                domain ?: url.host.lowercase(),
                path,
                expiry
            )
        }

        private fun domainMatches(host: String, domain: String): Boolean = host.equals(domain, ignoreCase = true) ||
            ('.' in domain && host.any { it.isLetter() } && ':' !in host && host.endsWith(".$domain", ignoreCase = true))
    }
}
