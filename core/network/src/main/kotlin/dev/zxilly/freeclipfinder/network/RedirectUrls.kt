package dev.zxilly.freeclipfinder.network

import dev.zxilly.freeclipfinder.protocol.canonicalHttpUrl
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.takeFrom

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
