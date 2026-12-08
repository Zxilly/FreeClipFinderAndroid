package com.example.freeclipfinder.data

import com.example.freeclipfinder.protocol.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.*

interface WireHttp {
  @GET suspend fun get(@Url url: String, @HeaderMap headers: Map<String, String>): Response<ResponseBody>
  @POST suspend fun json(@Url url: String, @HeaderMap headers: Map<String, String>, @Body body: JsonObject): Response<ResponseBody>
  @FormUrlEncoded @POST suspend fun form(@Url url: String, @HeaderMap headers: Map<String, String>, @FieldMap body: Map<String, String>): Response<ResponseBody>
}

class RetrofitWire(
  baseUrl: String,
  mediaType: String,
  cookieJar: CookieJar = CookieJar.NO_COOKIES,
  redirects: ((HttpUrl) -> Boolean)? = null,
) : WireTransport {
  private val http = Retrofit.Builder()
    .baseUrl(baseUrl)
    .client(OkHttpClient.Builder().cookieJar(cookieJar)
      .callTimeout(30, TimeUnit.SECONDS)
      .followRedirects(redirects != null)
      .followSslRedirects(false)
      .retryOnConnectionFailure(false)
      .addNetworkInterceptor { chain ->
        val request = chain.request()
        if (redirects != null && (!redirects(request.url) || request.url.username.isNotEmpty() || request.url.password.isNotEmpty())) {
          throw IOException("Untrusted redirect")
        }
        chain.proceed(request)
      }.build())
    .addConverterFactory(wireJson.asConverterFactory(mediaType.toMediaType()))
    .build().create(WireHttp::class.java)

  override suspend fun get(url: String, headers: Map<String, String>) = request { http.get(url, headers) }

  override suspend fun postJson(url: String, headers: Map<String, String>, body: JsonObject) =
    request { http.json(url, headers, body) }

  override suspend fun postForm(url: String, headers: Map<String, String>, body: Map<String, String>) =
    request { http.form(url, headers, body) }

  private suspend fun request(send: suspend () -> Response<ResponseBody>): WireReply = withContext(Dispatchers.IO) {
    val response = send()
    val body = (response.body() ?: response.errorBody())?.use { it.string() }.orEmpty()
    WireReply(response.raw().request.url.toString(), response.code(), body)
  }
}
