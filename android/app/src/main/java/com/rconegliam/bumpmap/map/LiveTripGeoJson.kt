package com.rconegliam.bumpmap.map

import com.rconegliam.bumpmap.detection.MAP_QUALITY
import com.rconegliam.bumpmap.detection.MEAN_SPEED
import com.rconegliam.bumpmap.recorder.LiveTrip
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

internal fun LiveTrip.toGeoJson(): FeatureCollection = FeatureCollection.fromFeatures(
    segments.flatMap { segment ->
        val points = segment.points.map { Point.fromLngLat(it.lon, it.lat) }
        val left = points[(points.size - 1) / 2]
        val right = points[points.size / 2]
        val labelPosition = Point.fromLngLat(
            (left.longitude() + right.longitude()) / 2,
            (left.latitude() + right.latitude()) / 2,
        )
        listOf(
            Feature.fromGeometry(LineString.fromLngLats(points)).apply {
                addStringProperty("kind", "segment")
                addBooleanProperty(LIVE_TRIP_SEGMENT, true)
                addStringProperty(MAP_QUALITY, segment.quality.code)
                addNumberProperty(MEAN_SPEED, segment.speedMps * 3.6)
            },
            Feature.fromGeometry(labelPosition).apply {
                addStringProperty("kind", "speed")
                addNumberProperty(MEAN_SPEED, segment.speedMps * 3.6)
            },
        )
    } + events.map { event ->
        Feature.fromGeometry(Point.fromLngLat(event.position.lon, event.position.lat)).apply {
            addStringProperty("kind", "event")
            addStringProperty("type", event.type.code)
        }
    },
)
