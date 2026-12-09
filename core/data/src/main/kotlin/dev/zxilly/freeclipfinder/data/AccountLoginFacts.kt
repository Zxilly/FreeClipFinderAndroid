package dev.zxilly.freeclipfinder.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.telephony.TelephonyManager
import dev.zxilly.freeclipfinder.protocol.AccountLoginFacts
import dev.zxilly.freeclipfinder.protocol.StAuthDevice
import java.util.Locale

internal fun accountLoginFacts(context: Context, account: String, accountUuid: String): AccountLoginFacts {
    val model = Build.MODEL.ifBlank { "unknown" }
    val userId = currentAndroidUserId()
    val hardwareId = unitedDeviceId(context, userId)
    val deviceId = hardwareId.ifBlank { accountUuid }
    return AccountLoginFacts(
        account = account.trim(),
        accountType = accountType(account),
        terminalType = model,
        osVersion = Build.VERSION.RELEASE,
        plmn = simOperator(context),
        language = language(context),
        deviceId = deviceId,
        deviceType = if (hardwareId.isBlank()) "6" else phoneType(context),
        deviceAlias = deviceAlias(context, model),
        terminalCategory = "-1",
        netType = netType(context),
        wifiSsid = "",
        uuid = accountUuid,
        deviceSecure = context.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceSecure == true,
        talkback = 0,
        clientVersion = "HwID_" + versionName(context),
        blackScreen = if (context.getSystemService(PowerManager::class.java)?.isInteractive == false) 1 else 0,
        osBrand = if (harmony()) "HARMONY" else "ANDROID",
        deviceBrand = Build.BRAND.uppercase(Locale.US)
    )
}

/** Builds StAuthDevice with the EXACT same deviceId / deviceType / uuid used during loginV3. */
internal fun accountStAuthDevice(context: Context, accountUuid: String): StAuthDevice {
    val model = Build.MODEL.ifBlank { "unknown" }
    val userId = currentAndroidUserId()
    val hardwareId = unitedDeviceId(context, userId)
    val deviceId = hardwareId.ifBlank { accountUuid }
    return StAuthDevice(
        uuid = accountUuid,
        deviceId = deviceId,
        deviceType = if (hardwareId.isBlank()) "6" else phoneType(context),
        terminalType = model,
        deviceSecure = context.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceSecure == true,
        wifiSsid = "",
        netType = netType(context),
        terminalCategory = "-1",
        clientVersion = "HwID_" + versionName(context),
        blackScreen = if (context.getSystemService(PowerManager::class.java)?.isInteractive == false) 1 else 0,
        osBrand = if (harmony()) "HARMONY" else "ANDROID",
        deviceBrand = Build.BRAND.uppercase(Locale.US)
    )
}

private fun currentAndroidUserId(): Int = runCatching {
    val method = Class.forName("android.os.UserHandle").getMethod("myUserId")
    method.invoke(null) as Int
}.getOrDefault(-1)

private fun accountType(raw: String): String {
    var value = raw.trim()
    if (value.startsWith("+")) value = value.replace("+", "00")
    return when {
        value.matches(Regex("^[0-9]{0,128}$")) -> "2"
        value.matches(Regex("^\\s*([A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*@([^\\.]+\\.)+\\w+)\\s*$")) -> "1"
        value.matches(Regex("^\\s*([A-Za-z0-9_\\-*]+(\\.[A-Za-z0-9_\\-*]+)*@([^\\.]+\\.)+\\w+)\\s*$")) -> "1"
        else -> "0"
    }
}

private fun unitedDeviceId(context: Context, userId: Int): String {
    if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return ""
    val id = runCatching { context.getSystemService(TelephonyManager::class.java)?.deviceId }.getOrNull().orEmpty()
    if (id.isBlank() || id.equals("unknown", ignoreCase = true) || id == "NULL") return ""
    return if (Build.VERSION.SDK_INT > 22 && userId != 0 && userId != -1) id + "_" + userId else id
}

private fun phoneType(context: Context): String {
    val type = runCatching { context.getSystemService(TelephonyManager::class.java)?.phoneType }.getOrDefault(TelephonyManager.PHONE_TYPE_NONE)
    return if (type == TelephonyManager.PHONE_TYPE_CDMA) "2" else "0"
}

private fun deviceAlias(context: Context, model: String): String {
    val unified = runCatching { Settings.Global.getString(context.contentResolver, "unified_device_name") }.getOrNull()
    return (unified?.takeIf { it.isNotBlank() } ?: model).filterNot { it.isSurrogate() }
}

private fun simOperator(context: Context): String {
    val telephony = context.getSystemService(TelephonyManager::class.java) ?: return "00000"
    val operator = runCatching {
        if (telephony.simState == TelephonyManager.SIM_STATE_READY) {
            telephony.simOperator.ifBlank { telephony.subscriberId?.take(5).orEmpty() }
        } else {
            ""
        }
    }.getOrDefault("")
    return operator.ifBlank { "00000" }
}

@Suppress("DEPRECATION")
private fun netType(context: Context): String {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return "NONE"
    val active = runCatching { manager.activeNetworkInfo }.getOrNull()
    if (active?.isAvailable != true) return "NONE"
    val wifi = runCatching { manager.getNetworkInfo(ConnectivityManager.TYPE_WIFI) }.getOrNull()
    val state = wifi?.state
    if (state == NetworkInfo.State.CONNECTED || state == NetworkInfo.State.CONNECTING) return "WIFI"
    val kind = runCatching { context.getSystemService(TelephonyManager::class.java)?.networkType }.getOrNull() ?: return "NONE"
    return when (kind) {
        TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT, TelephonyManager.NETWORK_TYPE_IDEN -> "2G"

        TelephonyManager.NETWORK_TYPE_LTE -> "4G"

        TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_EVDO_0, TelephonyManager.NETWORK_TYPE_EVDO_A,
        TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA, TelephonyManager.NETWORK_TYPE_HSPA,
        TelephonyManager.NETWORK_TYPE_EVDO_B, TelephonyManager.NETWORK_TYPE_EHRPD, TelephonyManager.NETWORK_TYPE_HSPAP -> "3G"

        else -> "NONE"
    }
}

private fun language(context: Context): String {
    val locale = context.resources.configuration.locales[0]
    val language = locale.language.lowercase(Locale.getDefault())
    val country = locale.country.uppercase(Locale.getDefault())
    val script = locale.script
    return if (script.isEmpty()) "$language-$country" else "$language-$script-$country"
}

private fun versionName(context: Context): String {
    val manager = context.packageManager
    for (name in listOf("com.huawei.hms", "com.huawei.hwid")) {
        val version = runCatching { manager.getPackageInfo(name, 0).versionName }.getOrNull()
        if (!version.isNullOrBlank()) return version
    }
    return ""
}

private fun harmony(): Boolean = runCatching {
    val type = Class.forName("com.huawei.system.BuildEx")
    type.getMethod("getOsBrand").invoke(null) == "harmony"
}.getOrDefault(false)
