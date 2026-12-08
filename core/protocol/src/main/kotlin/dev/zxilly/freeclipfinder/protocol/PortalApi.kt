package dev.zxilly.freeclipfinder.protocol

import dev.zxilly.freeclipfinder.model.Battery
import dev.zxilly.freeclipfinder.model.ComponentInfo
import dev.zxilly.freeclipfinder.model.CoordinateSystem
import dev.zxilly.freeclipfinder.model.Device
import dev.zxilly.freeclipfinder.model.DeviceEntry
import dev.zxilly.freeclipfinder.model.DeviceGroup
import dev.zxilly.freeclipfinder.model.LocationResult
import dev.zxilly.freeclipfinder.model.NetworkInfo
import dev.zxilly.freeclipfinder.model.Point
import dev.zxilly.freeclipfinder.model.Position
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

@Serializable
private class DeviceWire(
    @SerialName("deviceId") val id: String,
    @SerialName("deviceName") val name: String = "",
    @SerialName("deviceAliasName") val alias: String = "",
    @SerialName("model") val model: String = "",
    @SerialName("deviceTypeName") val typeName: String = "",
    @SerialName("deviceCategory") val category: JsonElement? = null,
    @SerialName("romVersion") val firmware: String = "",
    @SerialName("appVersion") val appVersion: String = "",
    @SerialName("deviceSn") val sn: String = "",
    @SerialName("deviceType") val type: Int,
    @SerialName("perDeviceType") val peripheralType: String = "",
    @SerialName("capability") val capabilities: List<String> = emptyList(),
    @SerialName("locateResult") val locateResult: JsonElement? = null
) {
    fun toDomain() = Device(
        id, name, alias, model, typeName, category.stringValue(), firmware, appVersion, sn, type, peripheralType,
        capabilities, PortalLocation.parse(locateResult)
    )
}

private object PortalLocation {
    fun parse(element: JsonElement?): LocationResult {
        val wrapper = element.objectValue() ?: return LocationResult()
        val root = wrapper.obj("locateResult") ?: wrapper.obj("result") ?: wrapper
        val locate = root.obj("locateInfo") ?: root
        val parts = root.items("cptLocateInfoList").ifEmpty { locate.items("cptLocateInfoList") }.mapNotNull { it.objectValue() }
        val stale = (root.text("exeResult") ?: locate.text("exeResult") ?: wrapper.text("exeResult")) == "900"
        val positions = sequenceOf(
            listOfNotNull(locate.position(CoordinateSystem.WGS84, stale, "latitude_WGS", "longitude_WGS")),
            listOfNotNull(locate.obj("coordinateInfo")?.let { it.position(CoordinateSystem.fromWire(it.text("sysType")), stale) }),
            parts.flatMap { part ->
                part.items("coordinateInfoList").mapNotNull { item ->
                    item.objectValue()?.let { it.position(CoordinateSystem.fromWire(it.text("sysType")), stale) }
                }
            },
            listOfNotNull(locate.position(CoordinateSystem.BD09, stale))
        ).firstOrNull { it.isNotEmpty() }.orEmpty()
        return LocationResult(
            positions = positions,
            components = parts.mapNotNull { part ->
                val id = part.text("cptList") ?: return@mapNotNull null
                val battery = part.obj("batteryStatus")
                ComponentInfo(
                    id,
                    battery?.percentage("percentage")?.let { Battery(it, battery.text("isCharging") == "1") },
                    part.text("connectType")
                )
            },
            battery = locate.percentage("battery"),
            stale = stale,
            locked = when (locate.text("isLockScreen")) {
                "true", "1" -> true
                "false", "0" -> false
                else -> null
            },
            network = locate.obj("networkInfo")?.let { NetworkInfo(it.text("name"), it.text("type"), it.text("signal")) }
        )
    }

    private fun JsonObject.percentage(key: String) = text(key)?.toIntOrNull()?.takeIf { it in 0..100 }

    private fun JsonObject.position(system: CoordinateSystem, stale: Boolean, lat: String = "latitude", lng: String = "longitude"): Position? {
        val latitude = text(lat)?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
        val longitude = text(lng)?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
        return Coordinates.position(
            Point(latitude, longitude),
            system,
            text("accuracy")?.toDoubleOrNull()?.takeIf { it.isFinite() },
            text("time")?.toLongOrNull(),
            stale
        )
    }
}

class PortalApi(
    private val transport: WireTransport,
    private val cookies: PortalSession,
    private val base: Url = Url(BASE),
    private val now: () -> Long = System::currentTimeMillis,
    private val monotonic: () -> Long = { System.nanoTime() / 1_000_000 },
    private val random: WireRandom = WireRandom()
) {
    private val bellStarts = mutableMapOf<String, Long>()

    suspend fun devices(): List<DeviceEntry> = list(DeviceGroup.OWNED, 2) + shared() + list(DeviceGroup.TAG, 1)

    suspend fun heartbeat() {
        val trace = trace()
        val url = URLBuilder(base.route("heartbeatCheck")).apply {
            wireParameter("checkType", "1")
            wireParameter("traceId", trace)
        }.build()
        check(transport.get(url, headers(url, trace, false, false)).json(), false)
    }

    suspend fun locate(entry: DeviceEntry): LocationResult {
        val trace = trace()
        return withTimeoutOrNull(30_000) {
            val device = entry.device
            val sender = if (entry.group == DeviceGroup.SHARED) entry.senderUserId ?: malformed("senderUserId") else null
            val start = post(
                "/findDevice/locate",
                trace,
                payload(
                    Command(
                        trace,
                        device.id,
                        device.type,
                        device.peripheralType,
                        sender = sender,
                        relation = sender?.let { 2 }
                    )
                )
            )
            var result = PortalLocation.parse(start)
            var sequence = 0
            while (true) {
                delay(2_000)
                val response = post(
                    "/findDevice/queryLocateResult",
                    trace,
                    payload(Poll(trace, device.id, device.type, device.peripheralType, sequence++)),
                    polling = true
                )
                result = result.merge(PortalLocation.parse(response))
                if (response.text("code") == "0" && (result.positions.isNotEmpty() || result.stale)) return@withTimeoutOrNull result
            }
            @Suppress("UNREACHABLE_CODE")
            result
        } ?: throw ProtocolException("LOCATE_TIMEOUT", Problem.OFFLINE)
    }

    fun bellRemainingMillis(entry: DeviceEntry): Long = synchronized(bellStarts) {
        bellStarts[entry.device.id]?.let { (it + 30_000 - monotonic()).coerceAtLeast(0) } ?: 0
    }

    suspend fun bell(entry: DeviceEntry, stop: Boolean) {
        if (!stop) {
            synchronized(bellStarts) {
                if (bellRemainingMillis(entry) > 0) throw ProtocolException("BELL_COOLDOWN", Problem.THROTTLED)
                bellStarts[entry.device.id] = monotonic()
            }
        }
        try {
            sendBell(entry, stop)
        } catch (error: Exception) {
            if (error !is IOException && (error !is ProtocolException || error.problem in setOf(Problem.REAUTH, Problem.FORMAT))) throw error
            delay(3_000)
            sendBell(entry, stop)
        }
    }

    private suspend fun sendBell(entry: DeviceEntry, stop: Boolean) {
        val trace = trace()
        val device = entry.device
        post(
            if (stop) "/findDevice/portalStopBellReq" else "/findDevice/portalBellReq",
            trace,
            payload(Command(trace, device.id, device.type, device.peripheralType)),
            bell = true
        )
    }

    private suspend fun list(group: DeviceGroup, location: Int): List<DeviceEntry> {
        val trace = trace()
        val json = post("/findDevice/getMobileDeviceList", trace, payload(ListRequest(trace, location)))
        return (json.obj("result") ?: json).items("deviceList").map { DeviceEntry(decodeDevice(it), group) }
    }

    private suspend fun shared(): List<DeviceEntry> {
        val trace = trace()
        val json = post("/findDevice/getShareGrantInfo", trace, payload(TraceRequest(trace)))
        return (json.obj("result") ?: json).items("shareGrantInfoList").flatMap { item ->
            val grant = item.objectValue() ?: malformed("shareGrantInfoList")
            val sender = grant.required("senderUserId")
            val devices = grant.items("deviceList").ifEmpty { listOfNotNull(grant.obj("deviceInfo") ?: grant.takeIf { it.containsKey("deviceId") }) }
            devices.map { DeviceEntry(decodeDevice(it), DeviceGroup.SHARED, sender) }
        }
    }

    private fun decodeDevice(element: JsonElement): Device {
        val obj = element.objectValue() ?: malformed("deviceList")
        return try {
            wireJson.decodeFromJsonElement<DeviceWire>(JsonObject(obj.filterValues { it != JsonNull })).toDomain()
        } catch (_: IllegalArgumentException) {
            malformed("deviceList")
        }
    }

    private fun trace() = random.trace(now() / 1_000)

    private fun headers(url: Url, trace: String, post: Boolean, bell: Boolean): Headers {
        val fields = cookies.fields(url)
        if (!PortalSession.valid(fields)) throw ProtocolException("990", Problem.REAUTH)
        return Headers.build {
            append(HttpHeaders.Accept, "application/json, text/plain, */*")
            append("X-Requested-With", "XMLHttpRequest")
            append(HttpHeaders.Origin, BASE)
            append("Referer", "$BASE/webFindPhone.html")
            append(HttpHeaders.UserAgent, USER_AGENT)
            if (post) append(HttpHeaders.ContentType, "application/json;charset=UTF-8")
            append("CSRFToken", PortalSession.csrf(fields)!!)
            append("userId", PortalSession.user(fields) ?: malformed("USER_ID"))
            append("x-hw-framework-type", if (bell) "0" else "web")
            append("x-hw-need-location", "1")
            append("x-hw-trace-id", trace)
            if (bell) append("x-hw-model", "noh-an00")
        }
    }

    private suspend fun post(
        endpoint: String,
        trace: String,
        body: JsonObject,
        bell: Boolean = false,
        polling: Boolean = false
    ): JsonObject {
        val url = base.route(endpoint)
        return check(transport.postJson(url, headers(url, trace, true, bell), body).json(), polling)
    }

    private fun check(response: JsonObject, polling: Boolean): JsonObject {
        val code = response.required("code")
        if (code == "0" || (polling && code == "1")) return response
        throw ProtocolException(
            code,
            if (code == "990") Problem.REAUTH else Problem.PROTOCOL,
            responseDescription(response.text("info"), cookies.fields(base).values)
        )
    }

    private inline fun <reified T> payload(value: T) = wireJson.encodeToJsonElement(value).jsonObject

    @Serializable private class TraceRequest(@SerialName("traceId") val trace: String)

    @Serializable private class ListRequest(
        @SerialName("traceId") val trace: String,
        @SerialName("tabLocation") val tab: Int,
        @SerialName("portalType") val portalType: Int = 0,
        @SerialName("deviceType") val deviceType: Int = 0
    )

    @Serializable private class Command(
        @SerialName("traceId") val trace: String,
        @SerialName("deviceId") val id: String,
        @SerialName("deviceType") val type: Int,
        @SerialName("perDeviceType") val peripheralType: String,
        @SerialName("cptList") val components: String = "",
        @SerialName("senderUserId") val sender: String? = null,
        @SerialName("relationType") val relation: Int? = null
    )

    @Serializable private class Poll(
        @SerialName("traceId") val trace: String,
        @SerialName("deviceId") val id: String,
        @SerialName("deviceType") val type: Int,
        @SerialName("perDeviceType") val peripheralType: String,
        @SerialName("sequence") val sequence: Int,
        @SerialName("presetDevice") val preset: Boolean = false
    )

    companion object {
        const val BASE = "https://cloud.huawei.com"
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }
}
