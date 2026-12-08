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
import dev.zxilly.freeclipfinder.protocol.CookieRecord
import dev.zxilly.freeclipfinder.protocol.LoginThrottle
import dev.zxilly.freeclipfinder.protocol.ServerKeys
import dev.zxilly.freeclipfinder.protocol.WireRandom
import dev.zxilly.freeclipfinder.protocol.toHex
import dev.zxilly.freeclipfinder.protocol.wireJson
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private val Context.settings by preferencesDataStore(name = "finder")

class FinderSettings(val account: String, val cookieMode: Boolean, val deviceId: String?, val refreshMinutes: Int)
class NetworkIds(val aaid: String, val udid: String)

@Singleton
class LocalState @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val cipher: LocalSecretCipher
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

    suspend fun hasToken(): Boolean = context.settings.data.first()[ACCESS_TOKEN] != null

    suspend fun token(): String {
        val value = context.settings.data.first()[ACCESS_TOKEN] ?: return ""
        return withContext(Dispatchers.IO) { cipher.decrypt("network", "access_token", value).decodeToString() }
    }

    suspend fun setToken(value: String) {
        val encrypted = if (value.isNotBlank()) {
            withContext(Dispatchers.IO) {
                cipher.encrypt("network", "access_token", value.encodeToByteArray())
            }
        } else {
            null
        }
        context.settings.edit {
            if (encrypted == null) it.remove(ACCESS_TOKEN) else it[ACCESS_TOKEN] = encrypted
        }
    }

    companion object {
        private val ACCOUNT = stringPreferencesKey("account")
        private val COOKIE_MODE = booleanPreferencesKey("cookie_mode")
        private val DEVICE_ID = stringPreferencesKey("device_id")
        private val FP = stringPreferencesKey("fingerprint")
        private val REFRESH = intPreferencesKey("refresh_minutes")
        private val AAID = stringPreferencesKey("aaid")
        private val UDID = stringPreferencesKey("udid")
        private val ATTEMPTS = stringPreferencesKey("login_attempts")
        private val ACCESS_TOKEN = stringPreferencesKey("encrypted_access_token")
        private val SERVER_KEY_VERSION = stringPreferencesKey("find_network_version")
        private val SERVER_KEY_PUBLIC_VERSION = stringPreferencesKey("server_pub_version")
        private val SERVER_KEY_ENCRYPTION = stringPreferencesKey("server_pub_encryption")
        private val SERVER_KEY_SIGNING = stringPreferencesKey("server_pub_signing")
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

    fun sessionOpened(): Long = preferences.getLong(SESSION_STARTED, 0L)
    fun sessionUser(): String? = preferences.getString(SESSION_USER, null)
    fun sessionOpened(time: Long, user: String?) = write {
        putLong(SESSION_STARTED, time)
        putString(SESSION_USER, user)
    }
    fun clearSession() = write {
        remove(COOKIES)
        remove(SESSION_STARTED)
        remove(SESSION_USER)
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
        private const val SESSION_STARTED = "session_started"
        private const val SESSION_USER = "session_user"
    }
}
