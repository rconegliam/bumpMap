package com.rconegliam.bumpmap.api

import kotlin.test.Test
import kotlin.test.assertEquals

class MapScoringTest {
    @Test
    fun usesBaselineWeightsRoundingAndSpeedCap() {
        assertEquals(0L, mapPenaltyPoints(100, 0))
        assertEquals(1L, mapPenaltyPoints(98, 0))
        assertEquals(25L, mapPenaltyPoints(0, 0))
        assertEquals(20L, mapPenaltyPoints(100, 1))
        assertEquals(45L, mapPenaltyPoints(0, 1))
        assertEquals(Int.MAX_VALUE * 20L, mapPenaltyPoints(100, Int.MAX_VALUE))
    }

    @Test
    fun usesExclusiveQualityCutoffs() {
        assertEquals(
            listOf("good", "fair", "fair", "poor", "poor", "bad"),
            listOf(7L, 8L, 19L, 20L, 39L, 40L).map(::mapQuality),
        )
    }
}
