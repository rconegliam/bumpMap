package com.rconegliam.bumpmap.map

import com.rconegliam.bumpmap.detection.EventType
import com.rconegliam.bumpmap.detection.GeoPoint
import com.rconegliam.bumpmap.detection.MAP_QUALITY
import com.rconegliam.bumpmap.detection.MEAN_SPEED
import com.rconegliam.bumpmap.detection.PENALTY_POINTS
import com.rconegliam.bumpmap.detection.POTHOLE_COUNT
import com.rconegliam.bumpmap.detection.RoadEvent
import com.rconegliam.bumpmap.detection.RoadQuality
import com.rconegliam.bumpmap.detection.RoadSegment
import com.rconegliam.bumpmap.detection.SPEED_BUMP_COUNT
import com.rconegliam.bumpmap.recorder.LiveTrip
import com.rconegliam.bumpmap.recorder.LiveTripBuffer
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

class LiveTripMapTest {
    @Test
    fun halvesOnlyPotholeCircleDimensions() {
        for ((original, pothole) in listOf(8f to 4f, 6f to 3f, 2f to 1f)) {
            assertArrayEquals(
                arrayOf("match", arrayOf("get", "type"), "pothole", pothole, original),
                obstacleCircleSize(original).toArray(),
            )
        }
    }

    @Test
    fun convertsLatestMeasurementsToMapFeaturesWithoutChangingEarlierSnapshot() {
        val pos = GeoPoint(-23.53, -46.76)
        val segment = RoadSegment(
            listOf(pos, pos.copy(lon = -46.7595)), 50.0, 10.0, 0.5, 0.6, 80, RoadQuality.GOOD,
        )
        val bump = RoadEvent(EventType.SPEED_BUMP, 1, pos, 10.0, 3.5)
        val pothole = bump.copy(tNs = 2, type = EventType.POTHOLE)
        val buffer = LiveTripBuffer(limit = 1)
        buffer.add(segment.copy(speedMps = 5.0))
        buffer.add(bump)
        val earlier = buffer.snapshot()
        buffer.add(segment)
        buffer.add(pothole)

        assertEquals(listOf(5.0), earlier.segments.map { it.speedMps })
        assertEquals(listOf(bump), earlier.events)
        val (line, speed, marker) = checkNotNull(buffer.snapshot().toGeoJson().features())
        assertEquals("segment", line.getStringProperty("kind"))
        assertEquals("good", line.getStringProperty(MAP_QUALITY))
        assertEquals(36.0, line.getNumberProperty(MEAN_SPEED).toDouble(), 0.001)
        assertEquals(2, (line.geometry() as LineString).coordinates().size)
        assertEquals("speed", speed.getStringProperty("kind"))
        assertEquals(36.0, speed.getNumberProperty(MEAN_SPEED).toDouble(), 0.001)
        assertEquals(-46.75975, (speed.geometry() as Point).longitude(), 0.000001)
        assertEquals("event", marker.getStringProperty("kind"))
        assertEquals("pothole", marker.getStringProperty("type"))
        assertEquals(Point.fromLngLat(pos.lon, pos.lat), marker.geometry())
    }

    @Test
    fun choosesTheTappedRoadAndPrefersTheDashedTripLineWhenBothAreEquallyClose() {
        val segment = RoadSegment(
            listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.01)),
            50.0, 10.0, 0.5, 0.6, 80, RoadQuality.GOOD,
        )
        val live = checkNotNull(LiveTrip(segments = listOf(segment)).toGeoJson().features()).first()
        val shared = Feature.fromGeometry(
            LineString.fromLngLats(listOf(Point.fromLngLat(0.0, 0.01), Point.fromLngLat(0.01, 0.01))),
        ).apply {
            addStringProperty(MAP_QUALITY, "poor")
            addNumberProperty(MEAN_SPEED, 20)
            addNumberProperty(POTHOLE_COUNT, 1)
            addNumberProperty(SPEED_BUMP_COUNT, 0)
            addNumberProperty(PENALTY_POINTS, 28)
        }

        fun tap(latitude: Double, features: List<Feature> = listOf(shared, live)) =
            nearestRoad(features, 0.015) { line -> abs(line.coordinates().first().latitude() - latitude) }

        assertEquals(RoadSelection(RoadQuality.GOOD, 36.0), tap(0.0))
        assertEquals(tap(0.0), tap(0.005))
        assertEquals(tap(0.0), tap(0.005, listOf(live, shared)))
        val sharedSelection = checkNotNull(tap(0.01))
        assertEquals(RoadQuality.POOR, sharedSelection.quality)
        assertEquals(20.0, sharedSelection.meanSpeedKmh, 0.001)
        assertEquals(1, sharedSelection.sharedMetrics?.potholes)
        assertNull(tap(0.04))
    }

    @Test
    fun zoomFits500MetersAcrossTheViewport() {
        assertEquals(15.77, drivingZoom(390.0, -23.53), 0.01)
        assertEquals(1.0, drivingZoom(780.0, -23.53) - drivingZoom(390.0, -23.53), 0.001)
        assertEquals(-1.0, drivingZoom(390.0, 60.0) - drivingZoom(390.0, 0.0), 0.001)
    }
}
