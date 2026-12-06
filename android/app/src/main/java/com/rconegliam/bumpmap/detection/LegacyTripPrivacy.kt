package com.rconegliam.bumpmap.detection

import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

internal fun trimLegacyDetections(lines: Sequence<String>): List<String>? {
    val segments = mutableListOf<RoadSegment>()
    val events = mutableListOf<RoadEvent>()
    for (line in lines) {
        val feature = runCatching { Feature.fromJson(line) }.getOrNull() ?: return null
        val properties = feature.properties() ?: return null
        fun string(key: String) = properties.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString
        fun number(key: String) = properties.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asDouble?.takeIf(Double::isFinite)
        fun timestamp(key: String) = properties.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asString?.toLongOrNull()?.takeIf { it >= 0L }
        val speed = number("speed_kmh")?.takeIf { it >= 0 }?.div(3.6) ?: return null
        when (string("kind")) {
            "segment" -> {
                val start = timestamp("start_ns") ?: return null
                val end = timestamp("end_ns") ?: return null
                if (end <= start || segments.lastOrNull()?.endNs?.let { start < it } == true) return null
                val points = (feature.geometry() as? LineString)?.coordinates()?.map { it.validPosition() ?: return null }
                    ?.takeIf { it.size in 2..128 } ?: return null
                val length = points.zipWithNext(Geo::distanceM).sum()
                val roughness = number("roughness")?.takeIf { it >= 0 } ?: return null
                if (length <= 0) return null
                segments += RoadSegment(
                    points, length, speed, rms = 0.0, roughness, pavementScore(roughness),
                    RoadQuality.GOOD, start, end,
                )
            }
            "event" -> {
                val point = (feature.geometry() as? Point)?.validPosition() ?: return null
                val type = EventType.entries.find { it.code == string("type") } ?: return null
                val time = timestamp("t_ns") ?: return null
                val peak = number("peak")?.takeIf { it >= 0 } ?: return null
                events += RoadEvent(type, time, point, speed, peak)
            }
            else -> return null
        }
    }
    val output = mutableListOf<String>()
    val privacy = TripPrivacy(SummaryObservations { output.add(it) })
    val pendingEvents = events.sortedBy { it.tNs }.iterator()
    var nextEvent = if (pendingEvents.hasNext()) pendingEvents.next() else null
    for (segment in segments) {
        val end = checkNotNull(segment.endNs)
        while (nextEvent != null && nextEvent.tNs <= end) {
            privacy.addEvent(nextEvent)
            nextEvent = if (pendingEvents.hasNext()) pendingEvents.next() else null
        }
        privacy.addSegment(segment)
        privacy.advance(end, end)
    }
    return output
}

private fun Point.validPosition(): GeoPoint? =
    if (latitude() in -90.0..90.0 && longitude() in -180.0..180.0) GeoPoint(latitude(), longitude()) else null
