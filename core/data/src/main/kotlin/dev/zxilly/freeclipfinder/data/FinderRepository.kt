package dev.zxilly.freeclipfinder.data

import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.zxilly.freeclipfinder.model.Device
import dev.zxilly.freeclipfinder.model.DeviceEntry
import dev.zxilly.freeclipfinder.model.DeviceGroup
import dev.zxilly.freeclipfinder.model.LocationResult
import dev.zxilly.freeclipfinder.model.PairingKey
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.network.KtorWire
import dev.zxilly.freeclipfinder.network.PortalCookies
import dev.zxilly.freeclipfinder.protocol.AccountLogin
import dev.zxilly.freeclipfinder.protocol.AccountLoginFlow
import dev.zxilly.freeclipfinder.protocol.AccountLoginOutcome
import dev.zxilly.freeclipfinder.protocol.AccountSiteOption
import dev.zxilly.freeclipfinder.protocol.FindNetworkApi
import dev.zxilly.freeclipfinder.protocol.LoginEndpoints
import dev.zxilly.freeclipfinder.protocol.NetworkIdentity
import dev.zxilly.freeclipfinder.protocol.OfflineLocationResolver
import dev.zxilly.freeclipfinder.protocol.PairingGateway
import dev.zxilly.freeclipfinder.protocol.PairingHandshake
import dev.zxilly.freeclipfinder.protocol.PairingKeyTransfer
import dev.zxilly.freeclipfinder.protocol.PairingLink
import dev.zxilly.freeclipfinder.protocol.PairingRecord
import dev.zxilly.freeclipfinder.protocol.PairingStage
import dev.zxilly.freeclipfinder.protocol.PortalApi
import dev.zxilly.freeclipfinder.protocol.PortalSession
import dev.zxilly.freeclipfinder.protocol.VerificationChannel
import dev.zxilly.freeclipfinder.protocol.silentToken
import dev.zxilly.freeclipfinder.protocol.stAuth
import dev.zxilly.freeclipfinder.protocol.usableServiceToken
import io.ktor.http.Url
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class FinderRepository @Inject constructor(
    private val local: LocalState,
    private val secrets: SecretStore,
    private val keys: PairingKeys,
    private val servers: ServerConfiguration,
    @param:ApplicationContext private val context: Context
) : PairingGateway {
    private val session = Mutex()
    private var legacyTokenCleared = false
    private var activeLoginFlow: AccountLoginFlow? = null
    private val portalBase = servers.portal
    private val cookies by lazy { PortalCookies(secrets.cookies(), secrets::updateCookies) }
    private val portal by lazy {
        PortalApi(KtorWire("application/json;charset=UTF-8", cookies), cookies, portalBase)
    }

    // Account Kit / OAuth calls manage their own cookies explicitly (or send none per isNeedUseSession=false).
    private val accountWire by lazy { KtorWire("application/json; charset=UTF-8") }
    private val accountTokens = AccountTokens(
        load = secrets::baseServiceToken,
        save = secrets::setBaseServiceToken,
        exchange = { request -> silentToken(accountWire, request) },
        refresh = { st, device, siteDomain -> stAuth(accountWire, st, device, siteDomain) },
        onDomainsUpdated = { siteDomain, oauthDomain -> secrets.updateSessionDomains(siteDomain, oauthDomain) }
    )
    private val network = FindNetworkApi(
        KtorWire("application/json; charset=UTF-8"),
        {
            val localIds = local.networkIds()
            NetworkIdentity(
                aaid = localIds.aaid,
                deviceId = localIds.udid,
                model = Build.MODEL.ifBlank { "Android" },
                token = userAccessToken(),
                language = Locale.getDefault().language.ifBlank { "zh" },
                osVersion = findNetworkOsType()
            )
        },
        servers.network
    )

    suspend fun settings() = local.settings()

    suspend fun sessionStatus(): SessionStatus = session.withLock {
        withContext(Dispatchers.IO) {
            val fields = cookies.fields(portalBase)
            if (!legacyTokenCleared) {
                local.clearLegacyAccessToken()
                if (secrets.baseServiceToken() == null) accountTokens.capturePortalToken(fields)
                legacyTokenCleared = true
            }
            val valid = accountTokens.available()
            val elapsed = System.currentTimeMillis() - secrets.sessionOpened()
            SessionStatus(valid, (7 * 24 * 60 * 60_000L - elapsed).coerceAtLeast(0), valid)
        }
    }

    suspend fun login(
        account: String,
        password: String,
        selectedOption: AccountSiteOption? = null
    ): AccountLoginOutcome = withContext(Dispatchers.IO) {
        val flow = if (selectedOption != null) {
            activeLoginFlow ?: AccountLoginFlow().also { activeLoginFlow = it }
        } else {
            AccountLoginFlow().also { activeLoginFlow = it }
        }
        val facts = accountLoginFacts(context, account, local.accountUuid())
        val outcome = flow.login(accountWire, password, facts, selectedOption)
        if (outcome is AccountLoginOutcome.SignedIn) {
            persistSignedIn(account, outcome.login)
            activeLoginFlow = null
        }
        outcome
    }

    suspend fun verifyLogin(
        account: String,
        password: String,
        code: String,
        channel: VerificationChannel? = null
    ): AccountLoginOutcome = withContext(Dispatchers.IO) {
        val flow = activeLoginFlow ?: throw ProtocolException("LOGIN_SESSION_EXPIRED", Problem.LOGIN)
        val outcome = flow.verify(accountWire, password, code, channel)
        if (outcome is AccountLoginOutcome.SignedIn) {
            persistSignedIn(account, outcome.login)
            activeLoginFlow = null
        }
        outcome
    }

    suspend fun resendVerificationCode(channel: VerificationChannel? = null): VerificationChannel = withContext(Dispatchers.IO) {
        val flow = activeLoginFlow ?: throw ProtocolException("LOGIN_SESSION_EXPIRED", Problem.LOGIN)
        flow.resendVerificationCode(accountWire, channel)
    }

    fun clearLoginFlow() {
        activeLoginFlow?.reset()
        activeLoginFlow = null
    }

    private suspend fun persistSignedIn(account: String, loggedIn: AccountLogin) {
        session.withLock {
            accountTokens.set(loggedIn.serviceToken)
            secrets.sessionOpened(
                time = System.currentTimeMillis(),
                user = loggedIn.userId,
                siteId = loggedIn.siteId,
                siteDomain = loggedIn.siteDomain,
                oauthDomain = loggedIn.oauthDomain
            )
            local.rememberLogin(account.trim(), cookieMode = false)
        }
    }

    suspend fun logout() = session.withLock {
        withContext(Dispatchers.IO) {
            clearLoginFlow()
            accountTokens.invalidate()
            cookies.replace(emptyList())
            secrets.clearSession()
            local.clearCachedLocations()
        }
    }

    suspend fun setToken(value: String) = session.withLock {
        val trimmed = value.trim()
        if (trimmed.isNotEmpty() && !usableServiceToken(trimmed)) throw ProtocolException("TOKEN_FORMAT", Problem.TOKEN)
        withContext(Dispatchers.IO) { accountTokens.set(trimmed.ifEmpty { null }) }
    }

    suspend fun refreshMinutes(value: Int) = local.refreshMinutes(value)
    suspend fun resetFingerprint() = local.resetFingerprint()

    suspend fun localDevices(): List<DeviceEntry> = portalOperation {
        val owner = secrets.sessionUser()?.takeIf(String::isNotBlank) ?: return@portalOperation emptyList()
        mergeCloudAndLocalDevices(emptyList(), keys.forOwner(owner))
    }

    suspend fun devices(): List<DeviceEntry> = portalOperation {
        if (PortalSession.valid(cookies.fields(portalBase))) {
            return@portalOperation portal.devices()
        }
        val ownerId = pairingOwner()
        val cloudDevices = network.userDevices()
        val localKeys = keys.forOwner(ownerId)
        mergeCloudAndLocalDevices(cloudDevices, localKeys)
    }

    suspend fun cachedLocations(): Map<String, LocationResult> = withContext(Dispatchers.IO) {
        local.cachedLocations()
    }

    suspend fun locate(entry: DeviceEntry): LocationResult = portalOperation {
        val resolved = if (PortalSession.valid(cookies.fields(portalBase))) {
            portal.locate(entry)
        } else {
            val ownerId = pairingOwner()
            val deviceKeys = keys.forDevice(entry.device.id, ownerId).ifEmpty {
                entry.device.sn.takeIf(String::isNotBlank)?.let { keys.forDevice(it, ownerId) }.orEmpty()
            }
            if (deviceKeys.isEmpty()) {
                throw ProtocolException("PAIRING_KEY_REQUIRED", Problem.MISSING)
            }
            OfflineLocationResolver(
                network,
                shortPeriodHint = local::shortPeriodHint,
                rememberShortPeriod = local::rememberShortPeriod,
                trace = { message -> android.util.Log.i("FinderLocate", message) }
            ).locate(deviceKeys)
        }
        if (resolved.positions.isNotEmpty()) {
            local.saveCachedLocation(entry.key, resolved)
        }
        resolved
    }
    suspend fun ring(entry: DeviceEntry, stop: Boolean) = portalOperation { portal.bell(entry, stop) }
    suspend fun heartbeat() = portalOperation { portal.heartbeat() }
    fun ringRemainingMillis(entry: DeviceEntry): Long = portal.bellRemainingMillis(entry)

    override suspend fun pair(link: PairingLink, address: String, displayName: String, stage: (PairingStage) -> Unit): List<PairingRecord> = session.withLock {
        withContext(Dispatchers.IO) {
            val ownerId = pairingOwner()
            accountTokens.requireServiceToken()
            PairingHandshake(network).bind(
                link,
                displayName,
                local::saveServerKeys,
                previousPairingTime = { uid, serial -> keys.previousPairingTime(uid, ownerId, serial) },
                save = { paired ->
                    keys.put(
                        paired.map { record ->
                            PairingKey(
                                record.fid, record.serial, address, record.mkTO, record.nonce, record.random,
                                record.bindTime, record.pairingTime, record.productId, record.displayName, record.uid, record.keyP,
                                record.skc, record.mkOs, ownerId
                            )
                        }
                    )
                },
                stage = stage
            )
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

    suspend fun exportPairingKeys(): PairingKeyExport = session.withLock {
        withContext(Dispatchers.IO) {
            val ownerId = secrets.sessionUser()?.takeIf(String::isNotBlank)
            val localKeys = if (ownerId != null) keys.forOwner(ownerId) else keys.all()
            if (localKeys.isEmpty()) throw ProtocolException("PAIRING_KEY_EMPTY", Problem.MISSING)
            val payload = PairingKeyTransfer.encode(localKeys)
            val deviceCount = localKeys.map { it.sn.ifBlank { it.fid } }.distinct().size
            PairingKeyExport(payload = payload, keyCount = localKeys.size, deviceCount = deviceCount)
        }
    }

    suspend fun importPairingKeys(payload: String): PairingKeyImport = session.withLock {
        withContext(Dispatchers.IO) {
            val ownerId = secrets.sessionUser()?.takeIf(String::isNotBlank)
            val decoded = PairingKeyTransfer.decode(payload, ownerId)
            keys.put(decoded)
            val deviceCount = decoded.map { it.sn.ifBlank { it.fid } }.distinct().size
            PairingKeyImport(keyCount = decoded.size, deviceCount = deviceCount)
        }
    }

    suspend fun unpair(key: PairingKey) = session.withLock {
        withContext(Dispatchers.IO) {
            val ownerId = pairingOwner()
            if (key.ownerId != null && key.ownerId != ownerId) throw ProtocolException("PAIRING_OWNER", Problem.ACCESS)
            network.unpair(key.fid)
            keys.delete(key.fid)
            val primary = key.sn.ifBlank { key.fid }
            if (keys.forDevice(primary, ownerId).isEmpty()) {
                val entry = DeviceEntry(Device(id = primary, type = 0), DeviceGroup.TAG)
                local.removeCachedLocation(entry.key)
            }
        }
    }

    private suspend fun userAccessToken(): String {
        val owner = pairingOwner()
        val accountUuid = local.accountUuid()
        val device = accountStAuthDevice(context, accountUuid)
        return accountTokens.accessToken(
            owner = owner,
            siteId = secrets.sessionSiteId(),
            device = device,
            siteDomain = secrets.sessionSiteDomain(),
            oauthDomain = secrets.sessionOauthDomain()
        )
    }

    private fun pairingOwner(): String = secrets.sessionUser()?.takeIf(String::isNotBlank) ?: throw ProtocolException("USER_ID", Problem.TOKEN)

    private suspend fun <T> portalOperation(block: suspend () -> T): T = session.withLock {
        withContext(Dispatchers.IO) { block() }
    }

    private fun mergeCloudAndLocalDevices(cloud: List<DeviceEntry>, localKeys: List<PairingKey>): List<DeviceEntry> {
        val fidToPrimary = HashMap<String, String>()
        val localByPrimary = LinkedHashMap<String, PairingKey>()
        for (key in localKeys) {
            val primary = key.sn.ifBlank { key.fid }
            fidToPrimary[key.fid] = primary
            fidToPrimary[primary] = primary
            if (primary !in localByPrimary || key.fid == primary) {
                localByPrimary[primary] = key
            }
        }
        val byPrimary = LinkedHashMap<String, DeviceEntry>()
        for (entry in cloud) {
            val primary = fidToPrimary[entry.device.id] ?: fidToPrimary[entry.device.sn] ?: entry.device.id
            val local = localByPrimary[primary]
            val model = entry.device.model.ifBlank { local?.productId.orEmpty() }
            val name = resolvedDeviceName(entry.device.name, local?.displayName.orEmpty(), model)
            val existing = byPrimary[primary]
            if (existing == null || entry.device.id == primary || entry.device.sn == primary) {
                byPrimary[primary] = DeviceEntry(
                    entry.device.copy(
                        id = primary,
                        sn = primary,
                        name = name.ifBlank { existing?.device?.name.orEmpty() },
                        model = model.ifBlank { existing?.device?.model.orEmpty() },
                        capabilities = emptyList()
                    ),
                    entry.group
                )
            }
        }
        for ((primary, key) in localByPrimary) {
            if (primary in byPrimary) continue
            byPrimary[primary] = DeviceEntry(
                Device(
                    id = primary,
                    name = resolvedDeviceName("", key.displayName, key.productId),
                    model = key.productId,
                    sn = primary,
                    type = 0,
                    capabilities = emptyList()
                ),
                DeviceGroup.TAG
            )
        }
        return byPrimary.values.toList()
    }

    private fun resolvedDeviceName(cloudName: String, localName: String, productId: String): String {
        val friendly = FindNetworkApi.friendlyModelName(productId)
        val cleanLocal = localName.takeUnless { it.startsWith("HUAWEI Find (") }
        return cloudName.takeIf(String::isNotBlank)
            ?: friendly.takeIf(String::isNotBlank)
            ?: cleanLocal?.takeIf(String::isNotBlank)
            ?: localName
    }

    private fun findNetworkOsType(): String = runCatching {
        val props = Class.forName("android.os.SystemProperties")
        val get = props.getMethod("get", String::class.java, String::class.java)
        val harmony = get.invoke(null, "hw_sc.build.platform.version", "") as? String
        if (!harmony.isNullOrBlank()) return "HarmonyOS_$harmony"
        val emui = get.invoke(null, "ro.build.version.emui", "") as? String
        if (!emui.isNullOrBlank()) return emui
        ""
    }.getOrDefault("")
}

class SessionStatus(val valid: Boolean, val approximateRemainingMs: Long, val hasToken: Boolean)

class PairingKeyExport(val payload: String, val keyCount: Int, val deviceCount: Int)

class PairingKeyImport(val keyCount: Int, val deviceCount: Int)

class ServerConfiguration(
    val portal: Url = Url(PortalApi.BASE),
    val network: Url = Url(FindNetworkApi.BASE),
    val login: LoginEndpoints = LoginEndpoints()
)
