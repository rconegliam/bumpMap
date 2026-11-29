package com.rconegliam.bumpmap.detection

import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

internal const val POTHOLE_COUNT = "potholes"
internal const val SPEED_BUMP_COUNT = "speed_bumps"
internal const val MEAN_SPEED = "speed_kmh"
internal const val MAP_QUALITY = "map_quality"
internal const val PENALTY_POINTS = "penalty_points"

internal data class RoadMapMetrics(
    val meanSpeedKmh: Double,
    val pavementScore: Int?,
    val potholes: Int,
    val speedBumps: Int,
    private val serverPenaltyPoints: Long? = null,
    private val serverQuality: RoadQuality? = null,
) {
    val penaltyPoints: Long
        get() = serverPenaltyPoints ?: computePenaltyPoints(
            pavementScore = pavementScore ?: 0,
            meanSpeedKmh = meanSpeedKmh,
            potholes = potholes,
            speedBumps = speedBumps,
        )

    val quality: RoadQuality
        get() = serverQuality ?: qualityForPenalty(penaltyPoints)

    companion object {
        fun from(feature: Feature): RoadMapMetrics? {
            if (feature.geometry() !is LineString) return null
            val speed = feature.getNumberProperty(MEAN_SPEED)?.toDouble()
                ?.takeIf { it.isFinite() && it >= 0 } ?: return null
            val potholes = feature.getNumberProperty(POTHOLE_COUNT)?.toInt()
                ?.takeIf { it >= 0 } ?: return null
            val speedBumps = feature.getNumberProperty(SPEED_BUMP_COUNT)?.toInt()
                ?.takeIf { it >= 0 } ?: return null
            val serverQuality = mapQualityProperty(feature)
            val serverPenalty = penaltyPointsProperty(feature)
            val pavementScore = mapPavementScore(feature)
            if (serverQuality != null && serverPenalty != null) {
                return RoadMapMetrics(
                    meanSpeedKmh = speed,
                    pavementScore = pavementScore,
                    potholes = potholes,
                    speedBumps = speedBumps,
                    serverPenaltyPoints = serverPenalty,
                    serverQuality = serverQuality,
                )
            }
            return RoadMapMetrics(
                meanSpeedKmh = speed,
                pavementScore = pavementScore ?: return null,
                potholes = potholes,
                speedBumps = speedBumps,
            )
        }
    }
}

private fun computePenaltyPoints(pavementScore: Int, meanSpeedKmh: Double, potholes: Int, speedBumps: Int): Long =
    ((100 - pavementScore.coerceIn(0, 100)) * 0.25 +
        (1.0 - meanSpeedKmh.coerceIn(0.0, 60.0) / 60.0) * 10).roundToInt() +
        potholes * 20L + speedBumps * 12L

private fun qualityForPenalty(penaltyPoints: Long): RoadQuality = when {
    penaltyPoints < 8 -> RoadQuality.GOOD
    penaltyPoints < 20 -> RoadQuality.FAIR
    penaltyPoints < 40 -> RoadQuality.POOR
    else -> RoadQuality.BAD
}

private fun mapQualityProperty(feature: Feature): RoadQuality? {
    val code = feature.properties()?.get(MAP_QUALITY)
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return null
    return RoadQuality.entries.firstOrNull { it.code == code }
}

private fun penaltyPointsProperty(feature: Feature): Long? {
    val raw = feature.properties()?.get(PENALTY_POINTS)
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble ?: return null
    if (!raw.isFinite() || raw < 0.0 || raw > Long.MAX_VALUE.toDouble() || raw % 1.0 != 0.0) return null
    return raw.toLong()
}

private fun mapPavementScore(feature: Feature): Int? {
    val roughness = feature.properties()?.get("roughness")
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
        ?.takeIf { it.isFinite() && it >= 0 }
        ?: return feature.getNumberProperty("score")?.toInt()
    return pavementScore(roughness)
}

private const val NEARBY_SEGMENTS = 8

internal fun archiveRecordingId(installationId: String, baseName: String): UUID =
    UUID.nameUUIDFromBytes("$installationId/$baseName".encodeToByteArray())

/** Rate each measured stretch using nearby detections from the same pass. */
internal fun mapFeatures(
    lines: Sequence<String>,
    recordingId: UUID,
    sourceId: UUID = recordingId,
): List<Feature> {
    val features = buildList<IndexedValue<Feature>> {
        val summaryPositions = mutableMapOf<String, Int>()
        lines.forEachIndexed { lineIndex, line ->
            val feature = runCatching { Feature.fromJson(line) }.getOrNull() ?: return@forEachIndexed
            val geometry = feature.geometry()
            val properties = feature.properties()
            if (geometry == null || properties == null) return@forEachIndexed
            if (geometry !is LineString && geometry !is Point) return@forEachIndexed
            val localId = (geometry as? LineString)?.let {
                feature.id()?.takeIf { id -> id.startsWith(SUMMARY_SEGMENT_ID_PREFIX) }
            }
            // A replacement keeps the first line's observation ID and ordering across retries.
            val position = localId?.let { summaryPositions.putIfAbsent(it, size) }
            val index = position?.let { get(it).index } ?: lineIndex
            val id = UUID.nameUUIDFromBytes("$sourceId/map/$index".encodeToByteArray())
            val observation = Feature.fromGeometry(geometry, properties, id.toString())
            observation.addStringProperty("recording_id", recordingId.toString())
            val row = IndexedValue(index, observation)
            if (position == null) add(row) else set(position, row)
        }
    }
    val segments = features.mapNotNull { (index, feature) ->
        val line = feature.geometry() as? LineString ?: return@mapNotNull null
        // The live recorder already matched obstacles across upload blocks.
        if (feature.hasProperty(POTHOLE_COUNT) && feature.hasProperty(SPEED_BUMP_COUNT)) return@mapNotNull null
        Segment(index, feature, line.coordinates())
    }

    for ((index, feature) in features) {
        val point = feature.geometry() as? Point ?: continue
        val type = feature.getStringProperty("type")
        if (type != EventType.POTHOLE.code && type != EventType.SPEED_BUMP.code) continue
        val insertion = segments.binarySearchBy(index) { it.index }.let { -it - 1 }
        // Sequence proximity keeps a later pass along the same street from receiving the event.
        val nearby = segments.subList(
            (insertion - NEARBY_SEGMENTS).coerceAtLeast(0),
            (insertion + NEARBY_SEGMENTS).coerceAtMost(segments.size),
        )
        var best: Segment? = null
        var bestDistance = MAX_EVENT_DISTANCE_METERS
        val eventTimeNs = feature.getNumberProperty("t_ns")?.toLong()
        for (candidate in nearby) {
            if (!candidate.covers(eventTimeNs)) continue
            val distance = candidate.distanceTo(point)
            if (distance < bestDistance ||
                (distance == bestDistance && best != null && abs(candidate.index - index) < abs(best.index - index))
            ) {
                best = candidate
                bestDistance = distance
            }
        }
        if (type == EventType.POTHOLE.code) best?.let { it.potholes++ }
        else best?.let { it.speedBumps++ }
    }

    for (segment in segments) {
        segment.feature.addNumberProperty(POTHOLE_COUNT, segment.potholes)
        segment.feature.addNumberProperty(SPEED_BUMP_COUNT, segment.speedBumps)
    }
    return features.map { (_, feature) ->
        // Elapsed time associates detections locally and is unnecessary in the shared map.
        feature.removeProperty("t_ns")
        feature.removeProperty("start_ns")
        feature.removeProperty("end_ns")
        feature
    }
}

private class Segment(val index: Int, val feature: Feature, points: List<Point>) {
    var potholes = 0
    var speedBumps = 0

    private val startNs = feature.getNumberProperty("start_ns")?.toLong()
    private val endNs = feature.getNumberProperty("end_ns")?.toLong()
    private val path = points.map { GeoPoint(it.latitude(), it.longitude()) }

    fun covers(eventTimeNs: Long?): Boolean =
        eventTimeNs == null || startNs == null || endNs == null || eventTimeNs in startNs..endNs

    fun distanceTo(point: Point): Double = Geo.distanceToPath(GeoPoint(point.latitude(), point.longitude()), path)
}
