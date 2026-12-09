package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.WireReply
import io.ktor.http.Headers
import io.ktor.http.Url
import java.security.SecureRandom
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

val wireJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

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

    /** Matches UiPairCenter.startPair: ByteUtil.bytesToHexString(PairComOperator.getNewSessionId().getBytes(UTF_8)). */
    fun pairingSessionId(): String {
        val digits = buildString(64) {
            repeat(64) { append(random.nextInt(10)) }
        }
        return digits.encodeToByteArray().toUpperHex()
    }
    fun trace(seconds: Long) = "01100_02_" + seconds + "_" + random.nextInt(100_000_000).toString().padStart(8, '0')
    fun reflush() = "0." + buildString { repeat(17) { append(random.nextInt(10)) } }
}

fun ByteArray.toHex(): String = toHexString(HexFormat.Default)

fun String.fromHex(): ByteArray = hexToByteArray(HexFormat.Default)

fun wireHex(value: String, field: String, size: Int? = null): ByteArray {
    val bytes = runCatching { value.fromHex() }.getOrElse { malformed(field) }
    if (size != null && bytes.size != size) malformed(field)
    return bytes
}

internal fun responseDescription(description: String?, secrets: Iterable<String> = emptyList()): String? = description?.let { raw ->
    secrets.filter(String::isNotEmpty).fold(raw) { cleaned, secret -> cleaned.replace(secret, "…") }
        .replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").take(240)
}?.takeIf(String::isNotBlank)

interface WireTransport {
    suspend fun get(url: Url, headers: Headers): WireReply<Url>
    suspend fun postJson(url: Url, headers: Headers, body: JsonObject): WireReply<Url>
    suspend fun postForm(url: Url, headers: Headers, body: Map<String, String>): WireReply<Url>
    suspend fun postText(url: Url, headers: Headers, mediaType: String, body: String): WireReply<Url> = throw ProtocolException("WIRE_FORMAT", Problem.FORMAT)
}

fun WireReply<*>.json(): JsonObject = requireSuccess().let {
    runCatching { wireJson.parseToJsonElement(body).objectValue() }.getOrNull() ?: malformed("JSON")
}
