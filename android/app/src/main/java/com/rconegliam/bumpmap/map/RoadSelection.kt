package com.rconegliam.bumpmap.map

import com.rconegliam.bumpmap.detection.MAP_QUALITY
import com.rconegliam.bumpmap.detection.MEAN_SPEED
import com.rconegliam.bumpmap.detection.RoadMapMetrics
import com.rconegliam.bumpmap.detection.RoadQuality
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString

internal const val LIVE_TRIP_SEGMENT = "live_trip"

internal data class RoadSelection(
    val quality: RoadQuality,
    val meanSpeedKmh: Double,
    val sharedMetrics: RoadMapMetrics? = null,
) {
    val isLive: Boolean get() = sharedMetrics == null
}

internal fun nearestRoad(
    features: List<Feature>,
    radius: Double,
    distanceTo: (LineString) -> Double,
): RoadSelection? {
    var nearest: RoadSelection? = null
    var bestDistance = radius
    for (feature in features) {
        val line = feature.geometry() as? LineString ?: continue
        val distance = distanceTo(line)
        if (distance > bestDistance) continue
        val selection = if (feature.getBooleanProperty(LIVE_TRIP_SEGMENT) == true) {
            val quality = RoadQuality.entries.firstOrNull { it.code == feature.getStringProperty(MAP_QUALITY) }
                ?: continue
            val speed = feature.getNumberProperty(MEAN_SPEED)?.toDouble() ?: continue
            RoadSelection(quality, speed)
        } else {
            val metrics = RoadMapMetrics.from(feature) ?: continue
            RoadSelection(metrics.quality, metrics.meanSpeedKmh, metrics)
        }
        // The dashed line is drawn over the shared line when both follow the same geometry.
        val liveOnTop = distance == bestDistance && selection.isLive && nearest?.isLive == false
        if (distance < bestDistance || liveOnTop) {
            bestDistance = distance
            nearest = selection
        }
    }
    return nearest
}
