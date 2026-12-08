package com.example.freeclipfinder.protocol

import java.security.SecureRandom
import kotlinx.serialization.json.*

enum class Problem { LOGIN, REAUTH, VERIFICATION, THROTTLED, ACCOUNT, TOKEN, ACCESS, MISSING, OWNED, NETWORK, OFFLINE, FORMAT, PROTOCOL }

class ProtocolException(val code: String, val problem: Problem, val detail: String? = null) :
  Exception(code)

val wireJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

fun JsonElement?.objectValue(): JsonObject? = when (this) {
  is JsonObject -> this
  is JsonPrimitive -> if (isString) runCatching { wireJson.parseToJsonElement(content) as? JsonObject }.getOrNull() else null
  else -> null
}

fun JsonElement?.arrayValue(): List<JsonElement> = when (this) {
  is JsonArray -> this
  is JsonPrimitive -> if (isString) runCatching { wireJson.parseToJsonElement(content) as? JsonArray }.getOrNull().orEmpty() else emptyList()
  else -> emptyList()
}

fun JsonElement?.stringValue(): String? = (this as? JsonPrimitive)?.contentOrNull
fun JsonObject.text(name: String) = get(name).stringValue()
fun JsonObject.obj(name: String) = get(name).objectValue()
fun JsonObject.items(name: String) = get(name).arrayValue()
fun JsonObject.required(name: String): String = text(name)?.takeIf(String::isNotBlank) ?: malformed(name)
fun malformed(field: String): Nothing = throw ProtocolException("WIRE_FORMAT", Problem.FORMAT, field)

class WireRandom(private val random: SecureRandom = SecureRandom()) {
  fun bytes(size: Int) = ByteArray(size).also(random::nextBytes)
  fun hex(size: Int) = bytes(size).toHex()
  fun pairingSessionId() = buildString {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    repeat(16) { append(alphabet[random.nextInt(alphabet.length)]) }
  }.encodeToByteArray().toHex()
  fun trace(seconds: Long) = "01100_02_" + seconds + "_" + random.nextInt(100_000_000).toString().padStart(8, '0')
  fun reflush() = "0." + buildString { repeat(17) { append(random.nextInt(10)) } }
}

fun ByteArray.toHex(): String = joinToString("") { byte ->
  val value = byte.toInt() and 255
  "0123456789abcdef"[value ushr 4].toString() + "0123456789abcdef"[value and 15]
}

fun String.fromHex(): ByteArray {
  require(length % 2 == 0 && all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
  return ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

fun wireHex(value: String, field: String, size: Int? = null): ByteArray {
  val bytes = runCatching { value.fromHex() }.getOrElse { malformed(field) }
  if (size != null && bytes.size != size) malformed(field)
  return bytes
}

internal fun responseDescription(description: String?, secrets: Iterable<String> = emptyList()): String? =
  description?.let { raw ->
    secrets.filter(String::isNotEmpty).fold(raw) { cleaned, secret -> cleaned.replace(secret, "…") }
      .replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").take(240)
  }?.takeIf(String::isNotBlank)

interface WireTransport {
  suspend fun get(url: String, headers: Map<String, String>): WireReply
  suspend fun postJson(url: String, headers: Map<String, String>, body: JsonObject): WireReply
  suspend fun postForm(url: String, headers: Map<String, String>, body: Map<String, String>): WireReply
}

class WireReply(val url: String, val status: Int, val body: String) {
  fun requireSuccess(): WireReply {
    if (status !in 200..299) throw ProtocolException(status.toString(), Problem.NETWORK)
    return this
  }

  fun json(): JsonObject = requireSuccess().let {
    runCatching { wireJson.parseToJsonElement(body).objectValue() }.getOrNull() ?: malformed("JSON")
  }
}
