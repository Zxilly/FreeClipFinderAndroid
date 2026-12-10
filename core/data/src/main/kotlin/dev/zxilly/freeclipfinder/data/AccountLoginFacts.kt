package dev.zxilly.freeclipfinder.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.telephony.TelephonyManager
import dev.zxilly.freeclipfinder.protocol.AccountLoginFacts
import dev.zxilly.freeclipfinder.protocol.StAuthDevice
import java.util.Locale

internal fun accountLoginFacts(context: Context, account: String, accountUuid: String): AccountLoginFacts {
    val model = Build.MODEL.ifBlank { "unknown" }
    // A regular Android app cannot rely on privileged hardware identifiers.
    // Keep the existing account UUID fallback for both login and token requests.
    return AccountLoginFacts(
        account = account.trim(),
        accountType = accountType(account),
        terminalType = model,
        osVersion = Build.VERSION.RELEASE,
        plmn = simOperator(context),
        language = language(context),
        deviceId = accountUuid,
        deviceType = "6",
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
    return StAuthDevice(
        uuid = accountUuid,
        deviceId = accountUuid,
        deviceType = "6",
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

private fun deviceAlias(context: Context, model: String): String {
    val unified = runCatching { Settings.Global.getString(context.contentResolver, "unified_device_name") }.getOrNull()
    return (unified?.takeIf { it.isNotBlank() } ?: model).filterNot { it.isSurrogate() }
}

private fun simOperator(context: Context): String {
    val telephony = context.getSystemService(TelephonyManager::class.java) ?: return "00000"
    val operator = runCatching {
        if (telephony.simState == TelephonyManager.SIM_STATE_READY) {
            telephony.simOperator
        } else {
            ""
        }
    }.getOrDefault("")
    return operator.ifBlank { "00000" }
}

private fun netType(context: Context): String {
    if (context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) != PackageManager.PERMISSION_GRANTED) return "NONE"
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return "NONE"
    val network = manager.activeNetwork ?: return "NONE"
    val capabilities = manager.getNetworkCapabilities(network) ?: return "NONE"
    // The active transport is public. The cellular radio subtype needs
    // telephony permissions this app does not request.
    return if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) "WIFI" else "NONE"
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
