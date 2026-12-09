package com.rconegliam.bumpmap.detection

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.maplibre.geojson.LineString

class SummaryObservationsTest {
    private val point = GeoPoint(-23.5, -46.8)
    private val recordingId = UUID.randomUUID()
    private val block = mutableListOf<String>()
    private val summaries = SummaryObservations { block.add(it) }

    @Test
    fun aFastPotholeDoesNotCountOnAnOtherwiseEligibleSegment() {
        summaries.addSegment(segment(100L, 200L))
        summaries.addEvent(RoadEvent(EventType.POTHOLE, 150L, point, 200.01 / 3.6, 6.0))
        summaries.addEvent(RoadEvent(EventType.POTHOLE, 160L, point, 200.0 / 3.6, 6.0))
        summaries.advance(eventsResolvedThroughNs = 200L, nextSegmentStartNs = 200L)

        assertEquals(1, obstacleCount(POTHOLE_COUNT))
        assertEquals(listOf(200.01, 200.0), mapFeatures(block.asSequence(), recordingId)
            .filterNot { it.geometry() is LineString }
            .map { it.getNumberProperty("speed_kmh").toDouble() })
    }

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
    fun pendingSegmentSurvivesInterruptionAndLaterReceivesItsObstacleCount() {
        summaries.addSegment(segment(100L, 200L))
        summaries.advance(eventsResolvedThroughNs = 149L, nextSegmentStartNs = 200L)
        assertEquals(200L, summaries.pendingSegmentEndNs)
        val pending = mapFeatures(block.asSequence(), recordingId).single()
        assertEquals(0, pending.getNumberProperty(SPEED_BUMP_COUNT).toInt())

        summaries.addEvent(RoadEvent(EventType.SPEED_BUMP, 150L, point, 8.0, 3.0))
        summaries.advance(eventsResolvedThroughNs = 300L, nextSegmentStartNs = 200L)
        val finished = mapFeatures(block.asSequence(), recordingId)
        assertEquals(2, finished.size)
        assertEquals(pending.id(), finished.single { it.geometry() is LineString }.id())
        assertEquals(1, obstacleCount(SPEED_BUMP_COUNT))
    }

    @Test
    fun closingBlockWithPendingSegmentKeepsItAvailableToUpload() {
        summaries.addSegment(segment(100L, 200L))
        summaries.advance(eventsResolvedThroughNs = 149L, nextSegmentStartNs = 200L)
        summaries.finishPendingSegments()
        assertEquals(null, summaries.pendingSegmentEndNs)
        assertEquals(0, obstacleCount(POTHOLE_COUNT))

        block.clear()
        summaries.addEvent(RoadEvent(EventType.POTHOLE, 250L, point, 8.0, 6.0))
        summaries.addSegment(segment(200L, 300L))
        summaries.advance(eventsResolvedThroughNs = 310L, nextSegmentStartNs = 300L)
        assertEquals(2, block.size)
        assertEquals(1, obstacleCount(POTHOLE_COUNT))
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
