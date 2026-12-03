package com.rconegliam.bumpmap.map

import com.rconegliam.bumpmap.detection.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DrivingHeadingTest {
    @Test
    fun usesGpsBearingInsteadOfCourseBetweenFixes() {
        val heading = DrivingHeading()
        assertNull(heading.update(GeoPoint(0.0, 0.0), 1, 2f, null))
        assertEquals(180f, heading.update(GeoPoint(0.0, 0.001), 2, 2f, 180f))
    }

    @Test
    fun doesNotInferCourseAcrossAnInterruptionInLiveFixes() {
        val heading = DrivingHeading()
        assertEquals(270f, heading.update(GeoPoint(0.0, 0.0), 1L, 2f, 270f))
        assertNull(heading.update(GeoPoint(0.0, 0.05), 10_000_000_000L, 2f, null))
        assertNull(heading.update(GeoPoint(0.0, 0.05), 11_000_000_000L, 2f, null))
        assertEquals(90f, heading.update(GeoPoint(0.0, 0.051), 12_000_000_000L, 2f, null))
    }

    @Test
    fun keepsUnknownBearingDistinctFromDueNorth() {
        val heading = DrivingHeading()
        val parked = GeoPoint(0.0, 0.0)
        assertNull(heading.update(parked, 1L, 2f, null))
        assertNull(heading.update(parked, 2L, 2f, null))
        assertEquals(0f, heading.update(parked, 3L, 2f, 0f))
    }

    @Test
    fun infersCourseAcrossAntimeridianAndRetainsItDuringDrift() {
        val heading = DrivingHeading()
        assertNull(heading.update(GeoPoint(0.0, 179.999), 1, 10f, null))
        assertEquals(90f, heading.update(GeoPoint(0.0, -179.999), 2, 10f, null))
        assertEquals(90f, heading.update(GeoPoint(0.00001, -179.999), 3, 10f, null))
        assertEquals(90f, heading.update(GeoPoint(0.0, 179.999), 1, 10f, 270f))
        assertEquals(270f, heading.update(GeoPoint(0.0, 179.999), 4, 10f, null))
    }
}
