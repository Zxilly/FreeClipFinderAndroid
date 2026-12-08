package com.example.freeclipfinder.protocol

import io.ktor.http.*

internal val Url.hasCredentials: Boolean get() = user != null || password != null

internal fun Url.sameOrigin(other: Url): Boolean =
  protocol == other.protocol && host.equals(other.host, ignoreCase = true) && port == other.port

internal fun wireUrlOrNull(raw: String): Url? {
  val text = raw.trim()
  if (!text.startsWith("http://", ignoreCase = true) && !text.startsWith("https://", ignoreCase = true)) return null
  return runCatching { Url(text).canonicalHttpUrl() }.getOrNull()
}

internal fun Url.resolveLocation(location: String): Url? {
  val target = location.trim()
  if (target.isEmpty() || target.any { it == '\\' || it.isISOControl() }) return null
  return runCatching {
    URLBuilder(this).apply {
      if (!target.startsWith("#")) {
        encodedParameters.clear()
        trailingQuery = false
      }
      encodedFragment = ""
      takeFrom(target)
    }.build().canonicalHttpUrl()
  }.getOrNull()
}

private fun Url.canonicalHttpUrl(): Url? {
  if (protocol != URLProtocol.HTTP && protocol != URLProtocol.HTTPS || host.isEmpty() ||
    host.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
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
internal fun String.encodeWireParameter(form: Boolean = false): String =
  encodeURLParameter(spaceToPlus = form).replace("~", "%7E").replace("%2A", "*")

internal fun URLBuilder.wireParameter(key: String, value: String) {
  encodedParameters.append(key.encodeWireParameter(), value.encodeWireParameter())
}
