package com.rconegliam.bumpmap.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapOrientationTest {
    @Test
    fun preferenceDefaultsToFreeRotationAndRetainsKnownModes() {
        assertEquals(MapOrientation.FREE, MapOrientation.fromPreference(null))
        assertEquals(MapOrientation.FREE, MapOrientation.fromPreference("unknown"))
        assertEquals(MapOrientation.FREE, MapOrientation.fromPreference("heading-up"))
        MapOrientation.entries.forEach { assertEquals(it, MapOrientation.fromPreference(it.key)) }
    }

    @Test
    fun onlyFreeRotationAllowsRotateGestures() {
        assertFalse(MapOrientation.NORTH_UP.allowsRotation)
        assertTrue(MapOrientation.FREE.allowsRotation)
    }
}
