package dev.zxilly.freeclipfinder.data

import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.protocol.AccountAccessToken
import dev.zxilly.freeclipfinder.protocol.PortalSession
import dev.zxilly.freeclipfinder.protocol.RefreshedServiceToken
import dev.zxilly.freeclipfinder.protocol.StAuthDevice
import dev.zxilly.freeclipfinder.protocol.usableServiceToken
import java.io.IOException

// FinderRepository serializes access with its session mutex.
internal class AccountTokens(
    private val load: () -> String?,
    private val save: (String?) -> Unit,
    private val exchange: suspend (baseSt: String, uuid: String, siteId: String) -> AccountAccessToken,
    private val refresh: suspend (baseSt: String, device: StAuthDevice) -> RefreshedServiceToken,
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private var cached: CachedToken? = null

    fun available(): Boolean = load()?.let(::usableServiceToken) == true

    fun set(value: String?) {
        cached = null
        save(value)
    }

    fun invalidate() {
        cached = null
    }

    fun capturePortalToken(fields: Map<String, String>) {
        if (!PortalSession.valid(fields)) return
        val token = fields["token"]?.takeIf(::usableServiceToken) ?: return
        try {
            set(token)
        } catch (_: IOException) {
            // Optional credential capture must not fail portal sign-in.
        }
    }

    fun requireServiceToken(): String {
        val baseSt = load()?.takeIf(String::isNotBlank) ?: throw ProtocolException("TOKEN_REQUIRED", Problem.TOKEN)
        if (!usableServiceToken(baseSt)) throw ProtocolException("TOKEN_FORMAT", Problem.TOKEN)
        return baseSt
    }

    suspend fun accessToken(owner: String, siteId: String, device: StAuthDevice): String {
        val now = monotonicMillis()
        cached?.let {
            if (it.owner == owner && it.siteId == siteId && it.uuid == device.uuid && now - it.started in 0 until it.validFor) return it.token
        }
        cached = null
        val baseSt = requireServiceToken()
        val response = try {
            exchange(baseSt, device.uuid, siteId)
        } catch (error: ProtocolException) {
            if (error.code != "invalid_grant") throw error
            val renewed = refresh(baseSt, device)
            if (renewed.userId?.let { it.isNotBlank() && it != owner } == true) {
                throw ProtocolException("ST_OWNER", Problem.TOKEN)
            }
            set(renewed.serviceToken)
            exchange(renewed.serviceToken, device.uuid, siteId)
        }
        val validFor = (response.expiresIn - EARLY_EXPIRY_SECONDS).coerceIn(0, MAX_CACHE_SECONDS) * 1_000
        if (validFor > 0) cached = CachedToken(owner, siteId, device.uuid, response.accessToken, now, validFor)
        return response.accessToken
    }

    private class CachedToken(val owner: String, val siteId: String, val uuid: String, val token: String, val started: Long, val validFor: Long)

    private companion object {
        const val EARLY_EXPIRY_SECONDS = 600L
        const val MAX_CACHE_SECONDS = 300L
    }
}
