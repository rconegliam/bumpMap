package com.rconegliam.bumpmap.detection

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.LineString

class SummaryObservationsTest {
    private val point = GeoPoint(-23.5, -46.8)
    private val recordingId = UUID.randomUUID()
    private val block = mutableListOf<String>()
    private val summaries = SummaryObservations { block.add(it) }

    @Test
    fun eventUploadedInPreviousBlockStillCountsOnTheNextSegment() {
        summaries.addEvent(RoadEvent(EventType.POTHOLE, 250L, point, 8.0, 6.0))
        summaries.addSegment(segment(100L, 200L))
        summaries.advance(eventsResolvedThroughNs = 260L, nextSegmentStartNs = 200L)
        assertEquals(2, block.size)
        assertEquals(0, obstacleCount(POTHOLE_COUNT))
        block.clear()

        summaries.addSegment(segment(200L, 300L))
        summaries.advance(eventsResolvedThroughNs = 310L, nextSegmentStartNs = 300L)
        assertEquals(1, block.size)
        assertEquals(1, obstacleCount(POTHOLE_COUNT))
    }

    @Test
    fun segmentWaitsForAnEventThatStartedBeforeTheBoundary() {
        summaries.addSegment(segment(100L, 200L))
        summaries.advance(eventsResolvedThroughNs = 149L, nextSegmentStartNs = 200L)
        assertTrue(block.isEmpty())

        summaries.addEvent(RoadEvent(EventType.SPEED_BUMP, 150L, point, 8.0, 3.0))
        summaries.advance(eventsResolvedThroughNs = 300L, nextSegmentStartNs = 200L)
        assertEquals(1, obstacleCount(SPEED_BUMP_COUNT))
    }

    private fun obstacleCount(kind: String): Int =
        mapFeatures(block.asSequence(), recordingId)
            .single { it.geometry() is LineString }
            .getNumberProperty(kind).toInt()

    private fun segment(startNs: Long, endNs: Long) = RoadSegment(
        points = listOf(point, Geo.destination(point, 0.0, 25.0)),
        lengthM = 25.0,
        speedMps = 8.0,
        rms = 0.5,
        roughness = 0.6,
        score = 100,
        quality = RoadQuality.GOOD,
        startNs = startNs,
        endNs = endNs,
    )
}
