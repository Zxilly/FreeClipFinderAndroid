package dev.zxilly.freeclipfinder.ble

data class Earbud(
    val address: String,
    val name: String,
    val rssi: Int,
    val connectable: Boolean = true,
    val advertisesFind: Boolean = false
) {
    val namedFreeClip: Boolean get() = name.contains("FreeClip", ignoreCase = true)
}

// Keep the last useful name and service information when an advertisement is
// followed by a scan response containing only one of the two.
fun List<Earbud>.withCandidate(seen: Earbud): List<Earbud> {
    if (!seen.connectable) return this
    val prior = firstOrNull { it.address == seen.address }
    val candidate = if (prior == null) {
        seen
    } else {
        seen.copy(
            name = if (prior.namedFreeClip || seen.name.startsWith("HUAWEI Find (")) prior.name else seen.name,
            advertisesFind = prior.advertisesFind || seen.advertisesFind
        )
    }
    return (filterNot { it.address == seen.address } + candidate).sortedWith(
        compareByDescending<Earbud> { it.namedFreeClip }
            .thenByDescending { it.advertisesFind }
            .thenByDescending { it.rssi }
            .thenBy { it.address }
    )
}

enum class Preflight { OPEN_CASE, TURN_ON, REFRESH, READY }

fun OfflineFindSnapshot.preflight(): Preflight = when {
    !info.isReady -> Preflight.OPEN_CASE
    switchState?.anyEnabled == false -> Preflight.TURN_ON
    info.findNetworkMac.isBlank() || info.findNetworkMac == "00:00:00:00:00:00" || info.findNetworkMac == "FF:FF:FF:FF:FF:FF" -> Preflight.REFRESH
    else -> Preflight.READY
}
