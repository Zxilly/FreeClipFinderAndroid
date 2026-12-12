package dev.zxilly.freeclipfinder.ui.devices

import dev.zxilly.freeclipfinder.model.DeviceEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Main-thread scheduler. Pairing and location work share the repository lock. */
internal class DeviceRefresh(
    private val scope: CoroutineScope,
    private val sync: suspend () -> Unit,
    private val fetch: suspend (DeviceEntry) -> Unit
) {
    private var active = false
    private var interval = 0
    private var timer: Job? = null
    private var list: Job? = null
    private val locations = mutableMapOf<String, Job>()

    fun configure(enabled: Boolean, minutes: Int) {
        if (active == enabled && interval == minutes) return
        val starting = enabled && !active
        active = enabled
        interval = minutes
        timer?.cancel()
        if (!active) {
            list?.cancel()
            locations.values.forEach { it.cancel() }
            locations.clear()
            return
        }
        if (starting) refresh()
        if (minutes > 0) {
            timer = scope.launch {
                while (true) {
                    delay(minutes * 60_000L)
                    refresh()
                }
            }
        }
    }

    fun refresh() {
        if (!active || list?.isActive == true || locations.values.any { it.isActive }) return
        list = scope.launch { sync() }
    }

    fun locate(entry: DeviceEntry, fromList: Boolean = false) {
        // The active list request will also locate the selected device.
        if (!active || (!fromList && list?.isActive == true) || locations[entry.key]?.isActive == true) return
        locations[entry.key] = scope.launch { fetch(entry) }
    }
}
