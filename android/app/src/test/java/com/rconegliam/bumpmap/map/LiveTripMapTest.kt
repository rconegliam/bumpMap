package com.rconegliam.bumpmap.map

import com.rconegliam.bumpmap.detection.EventType
import com.rconegliam.bumpmap.detection.GeoPoint
import com.rconegliam.bumpmap.detection.MAP_QUALITY
import com.rconegliam.bumpmap.detection.MEAN_SPEED
import com.rconegliam.bumpmap.detection.RoadEvent
import com.rconegliam.bumpmap.detection.RoadQuality
import com.rconegliam.bumpmap.detection.RoadSegment
import com.rconegliam.bumpmap.recorder.LiveTripBuffer
import org.junit.Assert.assertEquals
import org.junit.Test
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

class LiveTripMapTest {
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
    fun zoomFits500MetersAcrossTheViewport() {
        assertEquals(15.77, drivingZoom(390.0, -23.53), 0.01)
        assertEquals(1.0, drivingZoom(780.0, -23.53) - drivingZoom(390.0, -23.53), 0.001)
        assertEquals(-1.0, drivingZoom(390.0, 60.0) - drivingZoom(390.0, 0.0), 0.001)
    }
}
