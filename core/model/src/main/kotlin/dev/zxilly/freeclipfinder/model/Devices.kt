package dev.zxilly.freeclipfinder.model

data class Device(
    val id: String,
    val name: String = "",
    val alias: String = "",
    val model: String = "",
    val typeName: String = "",
    val category: String? = null,
    val firmware: String = "",
    val appVersion: String = "",
    val sn: String = "",
    val type: Int,
    val peripheralType: String = "",
    val capabilities: List<String> = emptyList(),
    val locateResult: LocationResult = LocationResult()
) {
    val displayName get() = alias.ifBlank { name.ifBlank { model.ifBlank { id } } }
    val canBell get() = "bell" in capabilities
}

enum class DeviceGroup { OWNED, SHARED, TAG }
data class DeviceEntry(val device: Device, val group: DeviceGroup, val senderUserId: String? = null) {
    val key get() = listOf(group.name, senderUserId.orEmpty(), device.id).joinToString("/")
    val canStopBell get() = device.canBell && (
        group == DeviceGroup.TAG ||
            (device.peripheralType.isNotBlank() && device.peripheralType != "0") ||
            listOfNotNull(device.typeName, device.category).any {
                it.contains("watch", ignoreCase = true) || it.contains("手表")
            }
        )
}

data class Battery(val percentage: Int, val charging: Boolean)
data class ComponentInfo(val id: String, val battery: Battery?, val connection: String?)
data class NetworkInfo(val name: String?, val type: String?, val signal: String?)
data class LocationResult(
    val positions: List<Position> = emptyList(),
    val components: List<ComponentInfo> = emptyList(),
    val battery: Int? = null,
    val stale: Boolean = false,
    val locked: Boolean? = null,
    val network: NetworkInfo? = null
) {
    /** A delayed lookup must not replace a timestamped fix with older or undated data. */
    fun predates(previousTime: Long?): Boolean {
        val known = previousTime ?: return false
        return positions.isNotEmpty() && (positions.mapNotNull { it.time }.maxOrNull() ?: Long.MIN_VALUE) < known
    }

    fun merge(next: LocationResult): LocationResult {
        if (next.predates(positions.mapNotNull { it.time }.maxOrNull())) return this
        val parts = components.associateByTo(linkedMapOf(), ComponentInfo::id)
        for (part in next.components) {
            val previous = parts[part.id]
            parts[part.id] = part.copy(battery = part.battery ?: previous?.battery, connection = part.connection ?: previous?.connection)
        }
        return LocationResult(
            next.positions.ifEmpty { positions },
            parts.values.toList(),
            next.battery ?: battery,
            next.stale || (next.positions.isEmpty() && stale),
            next.locked ?: locked,
            next.network ?: network
        )
    }
}
