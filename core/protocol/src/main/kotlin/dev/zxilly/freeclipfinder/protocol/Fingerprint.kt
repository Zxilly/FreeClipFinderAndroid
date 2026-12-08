package dev.zxilly.freeclipfinder.protocol

import java.security.MessageDigest
import java.util.TimeZone
import kotlin.io.encoding.Base64

object Fingerprint {
    private val deviceIdPattern = Regex("[0-9a-f]{84}", RegexOption.IGNORE_CASE)
    private val randomFieldPattern = Regex("[0-9a-f]{40}")

    fun validDeviceId(value: String?) = value != null && deviceIdPattern.matches(value)

    fun generate(deviceId: String?, random: WireRandom, now: Long): String = seal(
        now,
        -TimeZone.getDefault().getOffset(now) / 60_000,
        random.hex(20),
        random.hex(20),
        random.hex(20),
        deviceId?.takeIf(::validDeviceId)
    )

    fun seal(ett: Long, etz: Int, canvas: String, fonts: String, webgl: String, deviceId: String?): String {
        require(listOf(canvas, fonts, webgl).all(randomFieldPattern::matches))
        require(deviceId == null || validDeviceId(deviceId))
        val body = sortedMapOf(
            "bsh" to "638", "bsw" to "1019", "devs" to "", "ep" to "7b6062d2768e1cbe43f28edb797d0ca1a9b6d542", "epl" to "5",
            "epls" to "P226c8e06e8f3f3c3beed6ed1145927cef5965aaa%2CC7f67204e925623e4820fe0d288daaad7e4c37ae8%2CMad70024da17c63a482b1b58e65af7b1645519302%2CW22100365de750cfb19746f29f705e03c3e5cd4ee",
            "ips" to "", "nacn" to "Mozilla", "nan" to "Netscape", "nce" to "true", "nlg" to "zh-CN", "npf" to "Win32",
            "sah" to "720", "saw" to "1366", "sh" to "768", "sw" to "1366", "canvas" to canvas, "fonts" to fonts, "webgl" to webgl,
            "ett" to ett.toString(), "etz" to etz.toString()
        ).apply { if (deviceId != null) put("localStorage", deviceId) }.entries.joinToString("&") { (k, v) -> "$k=$v" }
        val text = "$body&cs=" + sha1(body)
        var state = 211
        return Base64.encode(
            wireBytes {
                for (character in text) {
                    state = character.code xor ((state - 1) and 255)
                    writeByte(state.toByte())
                }
            }
        )
    }

    fun unseal(sealed: String): Map<String, String> {
        val ignored = " \t\r\n"
        val normalized = sealed.trimEnd { it == '=' || it in ignored }.filterNot { it in ignored }
            .replace('-', '+').replace('_', '/')
        val bytes = try {
            Base64.withPadding(Base64.PaddingOption.ABSENT).decode(normalized)
        } catch (_: IllegalArgumentException) {
            malformed("fp")
        }
        var state = 211
        val source = bytes.wireSource()
        val decoded = buildString {
            while (!source.exhausted()) {
                val value = source.readByte().toInt() and 255
                append((value xor ((state - 1) and 255)).toChar())
                state = value
            }
        }
        val body = decoded.substringBeforeLast("&cs=", "")
        if (body.isEmpty() || sha1(body) != decoded.substringAfterLast("&cs=")) malformed("fp.cs")
        return body.split('&').associate { item ->
            if ('=' !in item) malformed("fp")
            item.substringBefore('=') to item.substringAfter('=')
        }
    }

    private fun sha1(value: String) = MessageDigest.getInstance("SHA-1").digest(value.encodeToByteArray()).toHex()
}
