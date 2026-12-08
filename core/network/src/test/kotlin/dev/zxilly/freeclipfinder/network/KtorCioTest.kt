package dev.zxilly.freeclipfinder.network

import dev.zxilly.freeclipfinder.protocol.json
import dev.zxilly.freeclipfinder.protocol.text
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.headersOf
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class KtorCioTest {
    @Test fun cioSendsExactContentTypeAndReadsGzipOnALocalSocket() = runBlocking {
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            routing {
                post("/echo") {
                    val text = buildJsonObject {
                        put("body", call.receiveText())
                        put("contentType", call.request.headers[HttpHeaders.ContentType])
                        put("compress", call.request.headers[HttpHeaders.AcceptEncoding])
                    }.toString()
                    val bytes = ByteArrayOutputStream().also { output ->
                        GZIPOutputStream(output).use { it.write(text.encodeToByteArray()) }
                    }.toByteArray()
                    call.response.headers.append(HttpHeaders.ContentEncoding, "gzip")
                    call.respondBytes(bytes, ContentType.Application.Json)
                }
            }
        }.start()
        try {
            val port = server.engine.resolvedConnectors().single().port
            val url = Url("http://127.0.0.1:$port/echo")
            KtorWire("application/json;charset=UTF-8").use { wire ->
                val body = buildJsonObject { put("literal", "A *~+ é") }
                val json = wire.postJson(url, headersOf("Content-Type", "application/json;charset=UTF-8"), body).json()
                assertEquals(body.toString(), json.text("body"))
                assertEquals("application/json;charset=UTF-8", json.text("contentType"))
                assertEquals("gzip", json.text("compress"))

                val form = wire.postForm(url, Headers.Empty, mapOf("literal" to "A *~+ é")).json()
                assertEquals("literal=A+*%7E%2B+%C3%A9", form.text("body"))
                assertEquals("application/x-www-form-urlencoded", form.text("contentType"))
            }
        } finally {
            server.stop(0, 2000)
        }
    }
}
