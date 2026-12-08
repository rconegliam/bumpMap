package com.rconegliam.bumpmap.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedViewportTest {
    @Test
    fun formatsVisibleBoundsInPublicEndpointOrder() {
        assertEquals("-47.0,-24.0,-46.0,-23.0", sharedViewportBbox(-47.0, -24.0, -46.0, -23.0))
    }

    @Test
    fun doesNotRequestOverlyWideOrTallViewports() {
        assertNull(sharedViewportBbox(-47.1, -24.0, -46.0, -23.0))
        assertNull(sharedViewportBbox(-47.0, -24.1, -46.0, -23.0))
    }

    @Test
    fun doesNotRequestInvalidOrEmptyViewports() {
        assertNull(sharedViewportBbox(179.7, 0.0, -179.8, 0.5))
        assertNull(sharedViewportBbox(179.7, 0.0, 180.1, 0.5))
        assertNull(sharedViewportBbox(0.0, 89.8, 0.5, 90.1))
        assertNull(sharedViewportBbox(0.0, 0.0, 0.0, 0.5))
        assertNull(sharedViewportBbox(0.0, Double.NaN, 0.5, 0.5))
    }
}
