package com.rconegliam.bumpmap.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapTargetTest {
    @Test
    fun preservesCoordinateOrderAndZoom() {
        assertEquals(MapTarget.Point(-23.5, -46.6, 17.5), MapTarget.point(-23.5, -46.6, 17.5))
        assertEquals(
            MapTarget.Bounds(-47.0, -24.0, -46.0, -23.0, 12.0),
            MapTarget.bounds(listOf(-47.0, -24.0, -46.0, -23.0), 12.0),
        )
        assertEquals(
            MapTarget.Point(-23.5, -46.6, 16.0),
            MapTarget.bounds(listOf(-46.6, -23.5, -46.6, -23.5), 16.0),
        )
    }

    @Test
    fun rejectsMissingOrInvalidCoordinates() {
        assertNull(MapTarget.bounds(null, 16.0))
        assertNull(MapTarget.bounds(emptyList(), 16.0))
        assertNull(MapTarget.bounds(listOf(-47.0, -24.0, null, -23.0), 16.0))
        assertNull(MapTarget.bounds(listOf(-46.0, -24.0, -47.0, -23.0), 16.0))
        assertNull(MapTarget.bounds(listOf(-47.0, -24.0, -46.0, 91.0), 16.0))
        assertNull(MapTarget.point(Double.NaN, -46.6, 17.5))
    }
}
