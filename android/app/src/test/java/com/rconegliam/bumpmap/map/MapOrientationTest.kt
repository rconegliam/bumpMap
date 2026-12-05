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
        MapOrientation.entries.forEach { assertEquals(it, MapOrientation.fromPreference(it.key)) }
    }

    @Test
    fun onlyHeadingUpTracksBearingAndOnlyWhileFollowing() {
        MapOrientation.entries.forEach { assertEquals(CameraMode.NONE, it.cameraMode(follow = false)) }
        assertEquals(CameraMode.TRACKING, MapOrientation.FREE.cameraMode(follow = true))
        assertEquals(CameraMode.TRACKING, MapOrientation.NORTH_UP.cameraMode(follow = true))
        assertEquals(CameraMode.TRACKING_GPS, MapOrientation.HEADING_UP.cameraMode(follow = true))
    }

    @Test
    fun northUpDisablesRotationEvenWhenNotFollowing() {
        assertFalse(MapOrientation.NORTH_UP.allowsRotation(follow = false))
        assertFalse(MapOrientation.NORTH_UP.allowsRotation(follow = true))
        assertTrue(MapOrientation.FREE.allowsRotation(follow = true))
        assertTrue(MapOrientation.HEADING_UP.allowsRotation(follow = false))
        assertFalse(MapOrientation.HEADING_UP.allowsRotation(follow = true))
    }
}
