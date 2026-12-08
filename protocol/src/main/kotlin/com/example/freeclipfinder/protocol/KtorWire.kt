package com.example.freeclipfinder.protocol

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import java.io.Closeable
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

class KtorWire internal constructor(
  private val mediaType: String,
  private val cookies: PortalCookies?,
  private val redirects: ((Url) -> Boolean)?,
  engine: HttpClientEngine?,
) : WireTransport, Closeable {
  constructor(
    mediaType: String,
    cookies: PortalCookies? = null,
    redirects: ((Url) -> Boolean)? = null,
  ) : this(mediaType, cookies, redirects, null)

  private val client = if (engine == null) HttpClient(CIO) {
    configureWire()
    engine {
      endpoint.connectAttempts = 1
    }
  } else HttpClient(engine) { configureWire() }

  override suspend fun get(url: String, headers: Map<String, String>) =
    request(url, HttpMethod.Get, headers, null)

  override suspend fun postJson(url: String, headers: Map<String, String>, body: JsonObject) =
    request(url, HttpMethod.Post, headers.withContentType(mediaType), wireJson.encodeToString(body).encodeToByteArray())

  override suspend fun postForm(url: String, headers: Map<String, String>, body: Map<String, String>): WireReply {
    val encoded = body.entries.joinToString("&") { (name, value) ->
      name.encodeWireParameter(form = true) + "=" + value.encodeWireParameter(form = true)
    }
    return request(url, HttpMethod.Post, headers.withContentType("application/x-www-form-urlencoded"), encoded.encodeToByteArray())
  }

  override fun close() = client.close()

  private suspend fun request(rawUrl: String, method: HttpMethod, headers: Map<String, String>, body: ByteArray?): WireReply =
    withContext(Dispatchers.IO) {
      withTimeoutOrNull(CALL_TIMEOUT_MS) { exchange(rawUrl, method, headers, body) }
        ?: throw SocketTimeoutException("HTTP call timed out")
    }

  private suspend fun exchange(rawUrl: String, method: HttpMethod, headers: Map<String, String>, body: ByteArray?): WireReply {
    var url = wireUrlOrNull(rawUrl) ?: untrusted()
    var activeMethod = method
    var activeBody = body
    var activeHeaders = headers
    repeat(MAX_REDIRECTS + 1) { redirectCount ->
      if (url.hasCredentials || redirects?.invoke(url) == false) untrusted()
      val response = client.request(url) {
        this.method = activeMethod
        for ((name, value) in activeHeaders) this.headers.append(name, value)
        // The v1 API previously inherited this User-Agent from the transport.
        if (HttpHeaders.UserAgent !in this.headers) this.headers.append(HttpHeaders.UserAgent, "okhttp/5.5.1")
        cookies?.header(url)?.let { cookie ->
          this.headers.remove(HttpHeaders.Cookie)
          this.headers.append(HttpHeaders.Cookie, cookie)
        }
        activeBody?.let { setBody(WireBody(it)) }
      }
      cookies?.absorb(url, response.headers.getAll(HttpHeaders.SetCookie).orEmpty())
      val status = response.status.value
      val location = response.headers[HttpHeaders.Location]
      if (redirects == null || status !in REDIRECT_CODES || location == null) {
        return WireReply(url.toString(), status,
          if (status == 204 || status == 205) "" else response.bodyAsText().removePrefix("\uFEFF"))
      }
      if (redirectCount == MAX_REDIRECTS) throw IOException("Too many redirects")
      val next = url.resolveLocation(location) ?: untrusted()
      if (next.protocol != url.protocol || next.hasCredentials || !redirects.invoke(next)) untrusted()
      if (!url.sameOrigin(next)) activeHeaders = activeHeaders.without(HttpHeaders.Authorization)
      if (activeMethod == HttpMethod.Post && status != 307 && status != 308) {
        activeMethod = HttpMethod.Get
        activeBody = null
        activeHeaders = activeHeaders.without(HttpHeaders.ContentType, HttpHeaders.ContentLength, HttpHeaders.TransferEncoding)
      }
      url = next
    }
    error("Redirect count exhausted")
  }

  private class WireBody(private val payload: ByteArray) : OutgoingContent.ByteArrayContent() {
    override val contentLength = payload.size.toLong()
    override fun bytes() = payload
  }

  private companion object {
    const val CALL_TIMEOUT_MS = 30_000L
    const val MAX_REDIRECTS = 20
    val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)

    fun HttpClientConfig<*>.configureWire() {
      expectSuccess = false
      followRedirects = false
      install(HttpTimeout) {
        requestTimeoutMillis = CALL_TIMEOUT_MS
        connectTimeoutMillis = 10_000
        socketTimeoutMillis = 10_000
      }
      install(ContentEncoding) { gzip() }
    }

    fun untrusted(): Nothing = throw IOException("Untrusted redirect")
    fun Map<String, String>.without(vararg names: String) =
      filterKeys { key -> names.none { it.equals(key, ignoreCase = true) } }
    fun Map<String, String>.withContentType(contentType: String) =
      without(HttpHeaders.ContentType) + (HttpHeaders.ContentType to contentType)
  }
}
