package dev.zxilly.freeclipfinder.protocol

import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodedPath

val Url.hasCredentials: Boolean get() = user != null || password != null

fun Url.sameOrigin(other: Url): Boolean = protocol == other.protocol && host.equals(other.host, ignoreCase = true) && port == other.port

internal fun wireUrlOrNull(raw: String): Url? {
    val text = raw.trim()
    if (!text.startsWith("http://", ignoreCase = true) && !text.startsWith("https://", ignoreCase = true)) return null
    return runCatching { Url(text).canonicalHttpUrl() }.getOrNull()
}

fun Url.canonicalHttpUrl(): Url? {
    if ((protocol != URLProtocol.HTTP && protocol != URLProtocol.HTTPS) || host.isEmpty() ||
        host.any { it.isWhitespace() || it.isISOControl() || it == '\\' }
    ) {
        return null
    }
    return URLBuilder(this).apply {
        host = host.lowercase()
        val clean = mutableListOf<String>()
        for ((index, segment) in encodedPathSegments.withIndex()) {
            when (segment.replace("%2e", ".", ignoreCase = true)) {
                "." -> if (index == encodedPathSegments.lastIndex) clean.add("")

                ".." -> {
                    if (clean.size > 1) clean.removeAt(clean.lastIndex)
                    if (index == encodedPathSegments.lastIndex) clean.add("")
                }

                else -> clean.add(segment)
            }
        }
        encodedPathSegments = if (clean.isEmpty() || clean == listOf("")) listOf("", "") else clean
    }.build()
}

// Preserve the established wire representation for spaces, asterisks and tildes.
fun String.encodeWireParameter(form: Boolean = false): String = encodeURLParameter(spaceToPlus = form).replace("~", "%7E").replace("%2A", "*")

internal fun URLBuilder.wireParameter(key: String, value: String) {
    encodedParameters.append(key.encodeWireParameter(), value.encodeWireParameter())
}

internal fun Url.route(path: String): Url = URLBuilder(this).apply {
    port = this@route.specifiedPort
    encodedPath = encodedPath.trimEnd('/') + "/" + path.trimStart('/')
}.build()

// CAS embeds these URLs in form fields and headers where an explicit default port is significant.
internal fun Url.wireValue(): String = buildString {
    append(protocol.name).append("://").append(host)
    if (specifiedPort != 0) append(':').append(specifiedPort)
    append(encodedPathAndQuery)
}
