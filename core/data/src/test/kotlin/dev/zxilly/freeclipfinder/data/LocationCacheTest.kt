package dev.zxilly.freeclipfinder.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.zxilly.freeclipfinder.model.CoordinateSystem
import dev.zxilly.freeclipfinder.model.LocationResult
import dev.zxilly.freeclipfinder.model.Point
import dev.zxilly.freeclipfinder.protocol.Coordinates
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocationCacheTest {
    private fun fix(time: Long?, lat: Double = 31.0, battery: Int? = null) = LocationResult(
        positions = listOf(Coordinates.position(Point(lat, 121.0), CoordinateSystem.WGS84, 12.0, time, stale = false)),
        battery = battery
    )

    @Test fun localAndVisibleFixNeverRegress() = runBlocking {
        val local = LocalState(ApplicationProvider.getApplicationContext<Application>())
        local.clearCachedLocations()
        val current = fix(200, battery = 75)
        local.saveCachedLocation("first", current)
        local.saveCachedLocation("second", fix(110))
        for (late in listOf(fix(100, 32.0, 3), fix(null, 33.0, 1), LocationResult())) {
            local.saveCachedLocation("first", late)
            assertEquals(current, current.merge(late))
        }
        val cached = local.cachedLocations().getValue("first")
        assertTrue(cached.stale && cached.positions.single().stale)
        assertEquals(200L, cached.positions.single().time)
        assertEquals(75, cached.battery)
        assertFalse(cached.merge(current).stale)

        local.saveCachedLocation("first", fix(300, 34.0))
        assertEquals(34.0, local.cachedLocations().getValue("first").positions.single().wgs84.latitude, 0.00001)
        assertEquals(75, local.cachedLocations().getValue("first").battery)
        local.removeCachedLocation("first")
        assertEquals(setOf("second"), local.cachedLocations().keys)
        local.clearCachedLocations()
    }
}
