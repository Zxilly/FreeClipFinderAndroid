package dev.zxilly.freeclipfinder.ui.devices

import dev.zxilly.freeclipfinder.model.CoordinateSystem
import dev.zxilly.freeclipfinder.model.Device
import dev.zxilly.freeclipfinder.model.DeviceEntry
import dev.zxilly.freeclipfinder.model.DeviceGroup
import dev.zxilly.freeclipfinder.model.LocationResult
import dev.zxilly.freeclipfinder.model.Point
import dev.zxilly.freeclipfinder.model.Position
import dev.zxilly.freeclipfinder.model.Problem
import dev.zxilly.freeclipfinder.model.ProtocolException
import dev.zxilly.freeclipfinder.model.UiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceRefreshTest {
    private val device = DeviceEntry(Device("buds", type = 1), DeviceGroup.TAG)
    private val names = mapOf(device.key to mapOf("left" to "Left"))
    private val point = Point(1.0, 2.0)
    private val fix = Position(point, CoordinateSystem.WGS84, null, 200L, false, point, point)
    private val cached = LocationResult(positions = listOf(fix), stale = true, battery = 12)

    @Test
    fun foregroundAndReturnFromBindingSyncEvenWhenTimerDisabled() = runTest {
        var starts = 0
        val refresh = DeviceRefresh(backgroundScope, { starts++ }, {})
        refresh.configure(true, 0)
        refresh.configure(true, 0)
        runCurrent()
        assertEquals(1, starts)
        advanceTimeBy(120_000)
        assertEquals(1, starts)
        refresh.configure(false, 0)
        refresh.refresh()
        runCurrent()
        assertEquals(1, starts)
        refresh.configure(true, 0)
        runCurrent()
        assertEquals(2, starts)
        refresh.refresh()
        runCurrent()
        assertEquals(3, starts)
    }

    @Test
    fun pairingPausesTimerAndReleasesOngoingLookups() = runTest {
        var starts = 0
        var cancelled = false
        val refresh = DeviceRefresh(backgroundScope, { starts++ }) {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        refresh.configure(true, 1)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(2, starts)
        refresh.locate(device)
        runCurrent()
        refresh.configure(false, 1)
        runCurrent()
        assertTrue(cancelled)
        advanceTimeBy(120_000)
        assertEquals(2, starts)
        refresh.configure(true, 1)
        runCurrent()
        assertEquals(3, starts)
    }

    @Test
    fun openingDetailDuringListSyncSharesTheLookupAndReopeningChecksAgain() = runTest {
        var lists = 0
        var lookups = 0
        lateinit var refresh: DeviceRefresh
        refresh = DeviceRefresh(backgroundScope, {
            lists++
            delay(100)
            refresh.locate(device, fromList = true)
        }) {
            lookups++
            delay(100)
        }
        refresh.configure(true, 0)
        refresh.refresh()
        refresh.locate(device)
        runCurrent()
        assertEquals(1, lists)
        assertEquals(0, lookups)
        advanceTimeBy(101)
        refresh.locate(device)
        refresh.refresh()
        refresh.locate(device)
        advanceTimeBy(101)
        assertEquals(1, lists)
        assertEquals(1, lookups)
        refresh.locate(device)
        runCurrent()
        assertEquals(2, lookups)
    }

    @Test
    fun localPreviewMergesLiveBatteryAndDoesNotClaimCloudSync() {
        val local = DevicesUi().withDevices(listOf(device), names, mapOf(device.key to cached), null)
        assertNull(local.lastSync)
        val state = local.details.getValue(device.key)
        assertTrue(state.canLocate(device))
        assertEquals(cached, state.latestLocation)
        val updated = device.copy(device = device.device.copy(locateResult = LocationResult(battery = 77)))
        val synced = local.withDevices(listOf(updated), names, emptyMap(), 500L)
        assertEquals(500L, synced.lastSync)
        val latest = synced.details.getValue(device.key).latestLocation
        assertEquals(cached.copy(battery = 77), latest)
    }

    @Test
    fun emptyOrOlderResponsesKeepAndLabelLastKnownPosition() {
        val detail = DetailUi(latestLocation = cached.copy(stale = false))
        val old = LocationResult(listOf(fix.copy(time = 100L)))
        for (result in listOf(old, LocationResult())) {
            val refreshed = detail.withLocation(device, result, 300L)
            assertEquals(cached, refreshed.latestLocation)
            assertEquals(300L, refreshed.checkedAt)
        }
        val fresh = LocationResult(listOf(fix.copy(time = 900L)))
        val success = detail.withLocation(device, fresh, 1_000L)
        assertEquals(fresh.positions, success.latestLocation?.positions)
        assertFalse(success.latestLocation!!.stale)
    }

    @Test
    fun catalogOutageStillLocatesLocalPairsButDoesNotRetryAccountErrors() {
        val other = device.copy(device = device.device.copy(id = "other"))
        val cloudOnly = device.copy(device = device.device.copy(id = "unpaired"))
        val pairs = names + (other.key to names.getValue(device.key))
        val ui = DevicesUi().withDevices(listOf(device, cloudOnly, other), pairs, emptyMap(), null)
        val failed = ui.withListStatus(UiState.Error(ProtocolException("IO", Problem.NETWORK)))
        assertEquals(listOf(other, device), failed.lookupTargets(other.key))
        val expired = ui.withListStatus(UiState.Error(ProtocolException("LOGIN", Problem.REAUTH)))
        assertTrue(expired.lookupTargets(device.key).isEmpty())
    }

    @Test
    fun failedNetworkSyncKeepsTheFixButClearsTheSuccessState() {
        val ready = DetailUi(location = UiState.Data(Unit), latestLocation = cached.copy(stale = false))
        val known = DevicesUi(devices = listOf(device), details = mapOf(device.key to ready), lastSync = 500L)
        val error = UiState.Error(ProtocolException("IO", Problem.NETWORK))
        val failed = known.withListStatus(error)
        assertEquals(500L, failed.lastSync)
        assertEquals(error, failed.details.getValue(device.key).location)
        assertEquals(cached, failed.details.getValue(device.key).latestLocation)
        assertFalse(failed.refreshing)
    }

    @Test
    fun cancellationAndUnpairCannotLeaveBusyOrCachedPositionBehind() {
        val detail = DetailUi(location = UiState.Loading, latestLocation = cached, keyNames = names.getValue(device.key))
        val loading = DevicesUi(devices = listOf(device), list = UiState.Data(Unit), details = mapOf(device.key to detail))
        assertTrue(loading.refreshing)
        val stopped = loading.stopLoading()
        assertFalse(stopped.refreshing)
        assertEquals(cached, stopped.details.getValue(device.key).latestLocation)
        val unpaired = stopped.withDevices(listOf(device), emptyMap(), mapOf(device.key to cached), 400L)
        val state = unpaired.details.getValue(device.key)
        assertFalse(state.canLocate(device))
        assertNull(state.latestLocation)
        val empty = unpaired.withDevices(emptyList(), emptyMap(), emptyMap(), 500L)
        assertTrue(empty.details.isEmpty())
    }
}
