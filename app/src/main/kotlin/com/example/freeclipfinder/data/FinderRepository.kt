package com.example.freeclipfinder.data

import android.os.Build
import com.example.freeclipfinder.protocol.*
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl

@Singleton
class FinderRepository @Inject constructor(
  private val local: LocalState,
  private val secrets: SecretStore,
  private val keys: PairingKeys,
  private val servers: ServerConfiguration,
) {
  private val session = Mutex()
  private val throttle = LoginThrottle(reserve = local::reserveLogin)
  private val portalBase = servers.portal.toHttpUrl()
  private val cookies by lazy { PortalCookies(secrets.cookies(), secrets::updateCookies) }
  private val portal by lazy {
    PortalApi(RetrofitWire(servers.portal, "application/json;charset=UTF-8", cookies), cookies, servers.portal.removeSuffix("/"))
  }
  private val network = FindNetworkApi(
    RetrofitWire(servers.network, "application/json; charset=UTF-8"),
    {
      val localIds = local.networkIds()
      NetworkIdentity(localIds.aaid, localIds.udid, Build.MODEL.ifBlank { "Android" }, local.token())
    },
    servers.network,
  )

  suspend fun settings() = local.settings()

  suspend fun sessionStatus(): SessionStatus = session.withLock {
    withContext(Dispatchers.IO) {
      val valid = PortalCookies.valid(cookies.fields(portalBase))
      val elapsed = System.currentTimeMillis() - secrets.sessionOpened()
      SessionStatus(valid, (7 * 24 * 60 * 60_000L - elapsed).coerceAtLeast(0), local.hasToken())
    }
  }

  suspend fun login(account: String, password: String, select: suspend (List<LoginSite>) -> LoginSite) {
    val staging = PortalCookies()
    val endpoints = servers.login
    val login = CasLogin(RetrofitWire(endpoints.cas, "application/json", staging, endpoints::allowed), staging, throttle, endpoints)
    val records = login.login(account, password, local.settings().deviceId, local::fingerprint, select)
    session.withLock {
      switchCookies(records)
      local.rememberLogin(account.trim(), cookieMode = false)
    }
  }

  suspend fun paste(raw: String) = session.withLock {
    val imported = PortalCookies.pasted(raw, portalBase)
    val staging = PortalCookies(imported)
    if (!PortalCookies.valid(staging.fields(portalBase))) throw ProtocolException("COOKIE_REQUIRED", Problem.REAUTH)
    switchCookies(imported)
    local.rememberLogin(null, cookieMode = true)
  }

  private suspend fun switchCookies(records: List<CookieRecord>) = withContext(Dispatchers.IO) {
    val previous = secrets.sessionUser()
    val current = PortalCookies(records).fields(portalBase)["USER_ID"]
    if (previous != null && previous != current) local.setToken("")
    cookies.replace(records)
    secrets.sessionOpened(System.currentTimeMillis(), current)
  }

  suspend fun logout() = session.withLock { withContext(Dispatchers.IO) {
    local.setToken("")
    cookies.replace(emptyList())
    secrets.clearSession()
  } }

  suspend fun setToken(value: String) = session.withLock {
    val trimmed = value.trim()
    if (trimmed.any { it !in '!'..'~' }) throw ProtocolException("TOKEN_FORMAT", Problem.TOKEN)
    local.setToken(trimmed)
  }

  suspend fun refreshMinutes(value: Int) = local.refreshMinutes(value)
  suspend fun resetFingerprint() = local.resetFingerprint()

  suspend fun devices(): List<DeviceEntry> = portalOperation { portal.devices() }
  suspend fun locate(entry: DeviceEntry): LocationResult = portalOperation { portal.locate(entry) }
  suspend fun ring(entry: DeviceEntry, stop: Boolean) = portalOperation { portal.bell(entry, stop) }
  suspend fun heartbeat() = portalOperation { portal.heartbeat() }
  fun ringRemainingMillis(entry: DeviceEntry): Long = portal.bellRemainingMillis(entry)

  suspend fun pair(link: PairingLink, address: String, displayName: String, stage: (PairingStage) -> Unit): List<PairingRecord> =
    session.withLock {
      withContext(Dispatchers.IO) {
        val ownerId = pairingOwner()
        if (!local.hasToken()) throw ProtocolException("TOKEN_REQUIRED", Problem.TOKEN)
        PairingHandshake(network).bind(link, displayName, local::saveServerKeys,
          previousPairingTime = { uid, serial -> keys.previousPairingTime(uid, ownerId, serial) },
          save = { paired ->
            keys.put(paired.map { record ->
              PairingKey(record.fid, record.serial, address, record.mkTO, record.nonce, record.random,
                record.bindTime, record.pairingTime, record.productId, record.displayName, record.uid, record.keyP,
                record.skc, record.mkOs, ownerId)
            })
          }, stage = stage)
      }
    }

  suspend fun pairedKeys(entry: DeviceEntry): List<PairingKey> = session.withLock {
    withContext(Dispatchers.IO) {
      val ownerId = pairingOwner()
      keys.forDevice(entry.device.id, ownerId).ifEmpty {
        entry.device.sn.takeIf(String::isNotBlank)?.let { keys.forDevice(it, ownerId) }.orEmpty()
      }
    }
  }

  suspend fun unpair(key: PairingKey) = session.withLock {
    withContext(Dispatchers.IO) {
      val ownerId = pairingOwner()
      if (key.ownerId != null && key.ownerId != ownerId) throw ProtocolException("PAIRING_OWNER", Problem.ACCESS)
      network.unpair(key.fid)
      keys.delete(key.fid)
    }
  }

  private fun pairingOwner(): String {
    val fields = cookies.fields(portalBase)
    if (!PortalCookies.valid(fields)) throw ProtocolException("990", Problem.REAUTH)
    return fields.getValue("USER_ID")
  }

  private suspend fun <T> portalOperation(block: suspend () -> T): T = session.withLock {
    try {
      withContext(Dispatchers.IO) { block() }
    } catch (error: ProtocolException) {
      if (error.problem == Problem.REAUTH && error.code == "990") withContext(Dispatchers.IO) { cookies.replace(emptyList()) }
      throw error
    }
  }
}

class SessionStatus(val valid: Boolean, val approximateRemainingMs: Long, val hasToken: Boolean)

class ServerConfiguration(
  val portal: String = PortalApi.BASE,
  val network: String = FindNetworkApi.BASE,
  val login: LoginEndpoints = LoginEndpoints(),
)
