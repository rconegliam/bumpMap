package com.rconegliam.bumpmap.detection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Feature

class TripPrivacyTest {
    private val origin = GeoPoint(-23.5, -46.8)
    private val written = mutableListOf<String>()
    private val privacy = TripPrivacy(SummaryObservations { written.add(it) })

    @Test
    fun releasesWholeInteriorSegmentsOnlyAfterTrailingDistanceAndResolution() {
        segment(0L, 180.0)
        segment(10L, 40.0)
        segment(20L, 30.0)
        privacy.addEvent(event(5L))
        privacy.addEvent(event(15L))
        privacy.addEvent(event(25L))
        privacy.advance(30L, 30L)
        assertTrue(written.isEmpty())

        segment(30L, 199.0)
        privacy.addEvent(event(35L))
        privacy.advance(40L, 40L)
        assertTrue(written.isEmpty())

        segment(40L, 1.0)
        assertEquals(30L, privacy.pendingSegmentEndNs)
        privacy.advance(29L, 50L)
        assertTrue(written.isEmpty())
        privacy.advance(50L, 50L)
        val features = written.map(Feature::fromJson)
        assertEquals(listOf(25L), features.filter { it.getStringProperty("kind") == "event" }
            .map { it.getNumberProperty("t_ns").toLong() })
        val segment = features.single { it.getStringProperty("kind") == "segment" }
        assertEquals(20L, segment.getNumberProperty("start_ns").toLong())
        assertEquals(1, segment.getNumberProperty(POTHOLE_COUNT).toInt())
        privacy.finish()
        assertEquals(2, written.size)
    }

    @Test
    fun doesNotPublishTheEndsOfAShortTripEvenAtAStop() {
        segment(0L, 200.0)
        segment(10L, 25.0)
        segment(20L, 174.0)
        privacy.addEvent(event(15L))
        privacy.finish()
        assertTrue(written.isEmpty())
    }

    @Test
    fun rebuildsOnlyOrderedLegacyInteriorAndDropsUntimedData() {
        val segments = (0 until 5).map { index ->
            val from = Geo.destination(origin, 0.0, index * 110.0)
            val to = Geo.destination(origin, 0.0, (index + 1) * 110.0)
            GeoJson.feature(RoadSegment(listOf(from, to), 110.0, 10.0, 0.5, 0.6, 100,
                RoadQuality.GOOD, index * 10L, (index + 1) * 10L))
        }
        val interior = event(25L).copy(position = Geo.destination(origin, 0.0, 275.0))
        val output = checkNotNull(trimLegacyDetections((segments + GeoJson.feature(interior)).asSequence()))
            .map(Feature::fromJson)
        assertEquals(listOf("event", "segment"), output.map { it.getStringProperty("kind") })
        assertEquals(1, output.last().getNumberProperty(POTHOLE_COUNT).toInt())
        assertEquals(null, trimLegacyDetections(segments.map { it.replace("start_ns", "unknown") }.asSequence()))
    }

    private fun event(time: Long) = RoadEvent(EventType.POTHOLE, time, origin, 10.0, 6.0)

    private fun segment(start: Long, length: Double) {
        privacy.addSegment(RoadSegment(
            listOf(origin, Geo.destination(origin, 0.0, length)), length, 10.0, 0.5, 0.6, 100,
            RoadQuality.GOOD, start, start + 10,
        ))
    }
}
