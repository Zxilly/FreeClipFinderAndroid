package com.example.freeclipfinder.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

class PortalCookies(
  records: List<CookieRecord> = emptyList(),
  private val onChange: (List<CookieRecord>) -> Unit = {},
  private val clock: () -> Long = System::currentTimeMillis,
) : CookieJar {
  private val cookies = LinkedHashMap<Triple<String, String, String>, Cookie>()

  init {
    load(records, clock())
  }

  @Synchronized
  override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
    val previous = LinkedHashMap(this.cookies)
    val now = clock()
    this.cookies.values.removeIf { it.expiresAt <= now }
    for (cookie in cookies) {
      val id = Triple(cookie.name, cookie.domain, cookie.path)
      if (cookie.expiresAt <= now) this.cookies.remove(id) else this.cookies[id] = cookie
    }
    if (previous != this.cookies) persistOrRestore(previous)
  }

  @Synchronized
  override fun loadForRequest(url: HttpUrl): List<Cookie> =
    cookies.values.filter { it.expiresAt > clock() && it.matches(url) }.sortedByDescending { it.path.length }

  @Synchronized
  fun replace(records: List<CookieRecord>) {
    val previous = LinkedHashMap(cookies)
    cookies.clear()
    load(records, clock())
    persistOrRestore(previous)
  }

  fun absorb(url: HttpUrl, setCookie: List<String>) = saveFromResponse(url, setCookie.mapNotNull { Cookie.parse(url, it) })

  @Synchronized
  fun records(): List<CookieRecord> =
    cookies.values.filter { it.expiresAt > clock() }.map { CookieRecord(it.domain, it.toString()) }

  fun fields(url: HttpUrl = PortalApi.BASE.toHttpUrl()): Map<String, String> = buildMap {
    loadForRequest(url).forEach { putIfAbsent(it.name, it.value) }
  }

  private fun load(records: List<CookieRecord>, now: Long) {
    for (record in records) {
      val url = HttpUrl.Builder().scheme("https").host(record.host).build()
      val cookie = Cookie.parse(url, record.header) ?: continue
      if (cookie.expiresAt > now) cookies[Triple(cookie.name, cookie.domain, cookie.path)] = cookie
    }
  }

  private fun persistOrRestore(previous: Map<Triple<String, String, String>, Cookie>) {
    try {
      onChange(records())
    } catch (error: Exception) {
      cookies.clear()
      cookies.putAll(previous)
      throw error
    }
  }

  companion object {
    private val csrfNames = listOf("CSRFToken", "hicloud_csrf", "csrf_token")

    fun csrf(fields: Map<String, String>): String? =
      csrfNames.firstNotNullOfOrNull { fields[it]?.takeIf(String::isNotBlank) }

    fun valid(fields: Map<String, String>): Boolean =
      csrf(fields) != null && !fields["USER_ID"].isNullOrBlank() &&
        (!fields["JSESSIONID"].isNullOrBlank() || !fields["hwwafsesid"].isNullOrBlank())

    fun pasted(raw: String, url: HttpUrl = PortalApi.BASE.toHttpUrl()): List<CookieRecord> {
      val fields = raw.trim().replaceFirst(Regex("^Cookie:\\s*", RegexOption.IGNORE_CASE), "")
        .split(';', '\n', '\r').mapNotNull {
          if ('=' !in it) return@mapNotNull null
          val (name, value) = it.trim().split('=', limit = 2)
          Cookie.parse(url, name.trim() + "=" + value.trim() + if (url.isHttps) "; Path=/; Secure" else "; Path=/")
        }
      return fields.map { CookieRecord(it.domain, it.toString()) }
    }
  }
}

@Serializable
class CookieRecord(@SerialName("host") val host: String, @SerialName("header") val header: String)
