package com.rconegliam.bumpmap.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.android.location.modes.CameraMode

class MapOrientationTest {
    @Test
    fun preferenceDefaultsToFreeRotationAndRetainsKnownModes() {
        assertEquals(MapOrientation.FREE, MapOrientation.fromPreference(null))
        assertEquals(MapOrientation.FREE, MapOrientation.fromPreference("unknown"))
        assertEquals(MapOrientation.CAR_UP, MapOrientation.fromPreference("car-up"))
        MapOrientation.entries.forEach { assertEquals(it, MapOrientation.fromPreference(it.key)) }
    }

    @Test
    fun onlyFreeRotationAllowsRotateGestures() {
        assertFalse(MapOrientation.NORTH_UP.allowsRotation)
        assertFalse(MapOrientation.CAR_UP.allowsRotation)
        assertTrue(MapOrientation.FREE.allowsRotation)
    }

    @Test
    fun carUpFollowsHeadingWithOrWithoutRecentering() {
        val carUp = MapOrientation.CAR_UP
        assertEquals(CameraMode.TRACKING_GPS, carUp.cameraMode(follow = true, hasHeading = true))
        assertEquals(CameraMode.NONE_GPS, carUp.cameraMode(follow = false, hasHeading = true))
    }

    @Test
    fun carUpKeepsTheCurrentBearingUntilHeadingIsKnown() {
        val carUp = MapOrientation.CAR_UP
        assertEquals(CameraMode.TRACKING, carUp.cameraMode(follow = true, hasHeading = false))
        assertEquals(CameraMode.NONE, carUp.cameraMode(follow = false, hasHeading = false))
    }

    @Test
    fun freeAndNorthUpIgnoreHeading() {
        listOf(MapOrientation.FREE, MapOrientation.NORTH_UP).forEach {
            assertEquals(CameraMode.TRACKING, it.cameraMode(follow = true, hasHeading = true))
            assertEquals(CameraMode.NONE, it.cameraMode(follow = false, hasHeading = true))
        }
    }
}
