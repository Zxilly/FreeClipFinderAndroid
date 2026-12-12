@file:Suppress("DEPRECATION")

package dev.zxilly.freeclipfinder.data

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.zxilly.freeclipfinder.model.CoordinateSystem
import dev.zxilly.freeclipfinder.model.LocationResult
import dev.zxilly.freeclipfinder.model.Point
import dev.zxilly.freeclipfinder.protocol.CookieRecord
import dev.zxilly.freeclipfinder.protocol.Coordinates
import dev.zxilly.freeclipfinder.protocol.LoginThrottle
import dev.zxilly.freeclipfinder.protocol.ServerKeys
import dev.zxilly.freeclipfinder.protocol.WireRandom
import dev.zxilly.freeclipfinder.protocol.objectValue
import dev.zxilly.freeclipfinder.protocol.text
import dev.zxilly.freeclipfinder.protocol.toHex
import dev.zxilly.freeclipfinder.protocol.wireJson
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val Context.settings by preferencesDataStore(name = "finder")

class FinderSettings(val account: String, val cookieMode: Boolean, val deviceId: String?, val refreshMinutes: Int)
class NetworkIds(val aaid: String, val udid: String)

@Singleton
class LocalState @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    suspend fun settings(): FinderSettings {
        val data = context.settings.data.first()
        return FinderSettings(data[ACCOUNT].orEmpty(), data[COOKIE_MODE] ?: false, data[DEVICE_ID], data[REFRESH] ?: 15)
    }

    suspend fun rememberLogin(account: String?, cookieMode: Boolean) {
        context.settings.edit {
            if (account != null) it[ACCOUNT] = account
            it[COOKIE_MODE] = cookieMode
        }
    }

    suspend fun fingerprint(deviceId: String, sealed: String) {
        context.settings.edit {
            it[DEVICE_ID] = deviceId
            it[FP] = sealed
        }
    }

    suspend fun resetFingerprint() {
        context.settings.edit {
            it.remove(DEVICE_ID)
            it.remove(FP)
        }
    }

    suspend fun refreshMinutes(minutes: Int) {
        require(minutes >= 0)
        context.settings.edit { it[REFRESH] = minutes }
    }

    suspend fun accountUuid(): String {
        val data = context.settings.edit {
            if (it[ACCOUNT_UUID].isNullOrBlank()) {
                val bytes = ByteArray(18)
                SecureRandom().nextBytes(bytes)
                it[ACCOUNT_UUID] = bytes.joinToString("") { byte -> "%02X".format(byte) }
            }
        }
        return data[ACCOUNT_UUID]!!
    }

    suspend fun networkIds(): NetworkIds {
        val data = context.settings.edit {
            if (it[AAID] == null) it[AAID] = UUID.randomUUID().toString()
            if (it[UDID] == null) it[UDID] = WireRandom().hex(32)
        }
        return NetworkIds(data[AAID]!!, data[UDID]!!)
    }

    suspend fun saveServerKeys(fnVersion: String, keys: ServerKeys) {
        context.settings.edit {
            it[SERVER_KEY_VERSION] = fnVersion
            it[SERVER_KEY_PUBLIC_VERSION] = keys.version
            it[SERVER_KEY_ENCRYPTION] = keys.encryption.toHex()
            it[SERVER_KEY_SIGNING] = keys.signing.toHex()
        }
    }

    suspend fun reserveLogin(account: String, now: Long): Boolean {
        val id = MessageDigest.getInstance("SHA-256").digest(account.encodeToByteArray()).toHex()
        var reserved = false
        context.settings.edit { settings ->
            val attempts = settings[ATTEMPTS]?.let { wireJson.decodeFromString<Map<String, List<Long>>>(it) }.orEmpty()
            val current = attempts.mapValues { (_, times) -> times.filter { it + LoginThrottle.WINDOW_MS > now } }
                .filterValues { it.isNotEmpty() }.toMutableMap()
            val recent = current[id].orEmpty()
            reserved = recent.size < LoginThrottle.MAX_ATTEMPTS
            if (reserved) current[id] = recent + now
            settings[ATTEMPTS] = wireJson.encodeToString(current)
        }
        return reserved
    }

    suspend fun clearLegacyAccessToken() {
        if (context.settings.data.first()[LEGACY_ACCESS_TOKEN] != null) {
            context.settings.edit { it.remove(LEGACY_ACCESS_TOKEN) }
        }
    }

    suspend fun shortPeriodHint(fid: String): Int? {
        val raw = context.settings.data.first()[SHORT_PERIOD_HINTS] ?: return null
        return runCatching { wireJson.decodeFromString<Map<String, Int>>(raw)[fid] }.getOrNull()
    }

    suspend fun rememberShortPeriod(fid: String, period: Int) {
        if (period <= 0) return
        context.settings.edit { settings ->
            val current = settings[SHORT_PERIOD_HINTS]
                ?.let { runCatching { wireJson.decodeFromString<Map<String, Int>>(it) }.getOrNull() }
                .orEmpty()
                .toMutableMap()
            val prev = current[fid] ?: 0
            if (period >= prev) {
                current[fid] = period
                settings[SHORT_PERIOD_HINTS] = wireJson.encodeToString(current)
            }
        }
    }

    suspend fun cachedLocations(): Map<String, LocationResult> {
        val raw = context.settings.data.first()[CACHED_LOCATIONS] ?: return emptyMap()
        val root = runCatching { wireJson.parseToJsonElement(raw).objectValue() }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, LocationResult>()
        for ((key, value) in root) {
            val obj = value.objectValue() ?: continue
            val lat = obj.text("lat")?.toDoubleOrNull() ?: continue
            val lng = obj.text("lng")?.toDoubleOrNull() ?: continue
            val accuracy = obj.text("accuracy")?.toDoubleOrNull()
            val time = obj.text("time")?.toLongOrNull()
            val battery = obj.text("battery")?.toIntOrNull()
            val pos = Coordinates.position(
                original = Point(lat, lng),
                system = CoordinateSystem.WGS84,
                accuracy = accuracy,
                time = time,
                stale = true
            )
            out[key] = LocationResult(positions = listOf(pos), battery = battery, stale = true)
        }
        return out
    }

    suspend fun saveCachedLocation(deviceKey: String, result: LocationResult) {
        val pos = result.positions.maxByOrNull { it.time ?: Long.MIN_VALUE } ?: return
        context.settings.edit { settings ->
            val existing = settings[CACHED_LOCATIONS]
                ?.let { runCatching { wireJson.parseToJsonElement(it).objectValue() }.getOrNull() }
                ?.toMutableMap()
                ?: LinkedHashMap()
            val previous = existing[deviceKey]?.objectValue()
            if (result.predates(previous?.text("time")?.toLongOrNull())) return@edit
            existing[deviceKey] = buildJsonObject {
                put("lat", pos.wgs84.latitude)
                put("lng", pos.wgs84.longitude)
                pos.accuracy?.let { put("accuracy", it) }
                pos.time?.let { put("time", it) }
                (result.battery ?: previous?.text("battery")?.toIntOrNull())?.let { put("battery", it) }
            }
            settings[CACHED_LOCATIONS] = JsonObject(existing).toString()
        }
    }

    suspend fun removeCachedLocation(deviceKey: String) {
        context.settings.edit { settings ->
            val raw = settings[CACHED_LOCATIONS] ?: return@edit
            val existing = runCatching { wireJson.parseToJsonElement(raw).objectValue() }.getOrNull() ?: return@edit
            settings[CACHED_LOCATIONS] = JsonObject(existing - deviceKey).toString()
        }
    }

    suspend fun clearCachedLocations() {
        context.settings.edit {
            it.remove(CACHED_LOCATIONS)
            it.remove(SHORT_PERIOD_HINTS)
        }
    }

    companion object {
        private val ACCOUNT = stringPreferencesKey("account")
        private val ACCOUNT_UUID = stringPreferencesKey("account_uuid")
        private val COOKIE_MODE = booleanPreferencesKey("cookie_mode")
        private val DEVICE_ID = stringPreferencesKey("device_id")
        private val FP = stringPreferencesKey("fingerprint")
        private val REFRESH = intPreferencesKey("refresh_minutes")
        private val AAID = stringPreferencesKey("aaid")
        private val UDID = stringPreferencesKey("udid")
        private val ATTEMPTS = stringPreferencesKey("login_attempts")
        private val LEGACY_ACCESS_TOKEN = stringPreferencesKey("encrypted_access_token")
        private val SERVER_KEY_VERSION = stringPreferencesKey("find_network_version")
        private val SERVER_KEY_PUBLIC_VERSION = stringPreferencesKey("server_pub_version")
        private val SERVER_KEY_ENCRYPTION = stringPreferencesKey("server_pub_encryption")
        private val SERVER_KEY_SIGNING = stringPreferencesKey("server_pub_signing")
        private val SHORT_PERIOD_HINTS = stringPreferencesKey("short_period_hints")
        private val CACHED_LOCATIONS = stringPreferencesKey("cached_locations")
    }
}

@Singleton
class SecretStore @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val preferences by lazy {
        val master = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context,
            "finder-secrets",
            master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun cookies(): List<CookieRecord> = preferences.getString(COOKIES, null)?.let { wireJson.decodeFromString<List<CookieRecord>>(it) }.orEmpty()

    fun updateCookies(cookies: List<CookieRecord>) = write {
        if (cookies.isEmpty()) remove(COOKIES) else putString(COOKIES, wireJson.encodeToString(cookies))
    }

    fun baseServiceToken(): String? = preferences.getString(BASE_ST, null)

    fun setBaseServiceToken(value: String?) = write {
        // An explicit clear must survive a restart with the same imported cookies.
        putString(BASE_ST, value.orEmpty())
    }

    fun sessionOpened(): Long = preferences.getLong(SESSION_STARTED, 0L)
    fun sessionUser(): String? = preferences.getString(SESSION_USER, null)
    fun sessionSiteId(): String = preferences.getString(SESSION_SITE_ID, null)?.takeIf(String::isNotBlank) ?: "1"
    fun sessionSiteDomain(): String? = preferences.getString(SESSION_SITE_DOMAIN, null)?.takeIf(String::isNotBlank)
    fun sessionOauthDomain(): String? = preferences.getString(SESSION_OAUTH_DOMAIN, null)?.takeIf(String::isNotBlank)

    fun sessionOpened(
        time: Long,
        user: String?,
        siteId: String = "1",
        siteDomain: String? = null,
        oauthDomain: String? = null
    ) = write {
        putLong(SESSION_STARTED, time)
        putString(SESSION_USER, user)
        putString(SESSION_SITE_ID, siteId.ifBlank { "1" })
        if (!siteDomain.isNullOrBlank()) putString(SESSION_SITE_DOMAIN, siteDomain) else remove(SESSION_SITE_DOMAIN)
        if (!oauthDomain.isNullOrBlank()) putString(SESSION_OAUTH_DOMAIN, oauthDomain) else remove(SESSION_OAUTH_DOMAIN)
    }

    fun updateSessionDomains(siteDomain: String?, oauthDomain: String?) = write {
        if (!siteDomain.isNullOrBlank()) putString(SESSION_SITE_DOMAIN, siteDomain)
        if (!oauthDomain.isNullOrBlank()) putString(SESSION_OAUTH_DOMAIN, oauthDomain)
    }

    fun clearSession() = write {
        remove(COOKIES)
        remove(SESSION_STARTED)
        remove(SESSION_USER)
        remove(SESSION_SITE_ID)
        remove(SESSION_SITE_DOMAIN)
        remove(SESSION_OAUTH_DOMAIN)
        remove(BASE_ST)
    }

    private fun write(update: SharedPreferences.Editor.() -> Unit) {
        try {
            if (!preferences.edit().apply(update).commit()) throw IOException("Encrypted storage write failed")
        } catch (error: RuntimeException) {
            throw IOException("Encrypted storage write failed", error)
        }
    }

    companion object {
        private const val COOKIES = "cookie_jar"
        private const val BASE_ST = "base_service_token"
        private const val SESSION_STARTED = "session_started"
        private const val SESSION_USER = "session_user"
        private const val SESSION_SITE_ID = "session_site_id"
        private const val SESSION_SITE_DOMAIN = "session_site_domain"
        private const val SESSION_OAUTH_DOMAIN = "session_oauth_domain"
    }
}
