package com.misura.phone.brain

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Phone, 11 Dec: indoors no fix came within 5 s and the café search said "couldn't get your location". Invented coordinates. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhoneLocationTest {
    private val ctx = ApplicationProvider.getApplicationContext<Application>()
    private val lm = ctx.getSystemService(LocationManager::class.java)
    private val min = 60_000_000_000L

    private fun cached(ageMin: Long) = Location(LocationManager.NETWORK_PROVIDER).apply {
        latitude = 10.5; longitude = 20.25; time = System.currentTimeMillis()
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos() - ageMin * min
    }

    private fun setUp(ageMin: Long) {
        shadowOf(ctx).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        SystemClock.setCurrentTimeMillis(3 * 60 * 60_000L) // the phone has been up 3 h
        shadowOf(lm).setLocationEnabled(true)
        shadowOf(lm).setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        shadowOf(lm).setLastKnownLocation(LocationManager.NETWORK_PROVIDER, cached(ageMin))
        PhoneLocation.held.keep(0.0 to 0.0, 0) // nothing fresh held from another test
    }

    @Test fun noFreshFixInTimeUsesACachedOneUpTo30MinutesOld() = runBlocking {
        setUp(ageMin = 20)
        assertEquals(10.5 to 20.25, PhoneLocation.now(ctx))
    }

    @Test fun aCachedFixOlderThan30MinutesIsNeverUsed() = runBlocking {
        setUp(ageMin = 45)
        assertNull(PhoneLocation.now(ctx))
    }
}
