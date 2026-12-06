package com.rconegliam.bumpmap.detection

import kotlin.math.roundToLong

internal const val SUMMARY_SEGMENT_ID_PREFIX = "summary-segment:"

/** Minimal GeoJSON writer; numbers always use '.' whatever the device locale. */
object GeoJson {
    fun feature(segment: RoadSegment): String = segmentFeature(segment, "", "")

    internal fun summarySegment(segment: RoadSegment, index: Int, potholes: Int, speedBumps: Int): String =
        segmentFeature(
            segment,
            ""","id":"$SUMMARY_SEGMENT_ID_PREFIX$index"""",
            ""","potholes":$potholes,"speed_bumps":$speedBumps""",
        )

    private fun segmentFeature(segment: RoadSegment, id: String, obstacles: String): String {
        val coordinates = segment.points.joinToString(",") { "[${coord(it.lon)},${coord(it.lat)}]" }
        val interval = if (segment.startNs != null && segment.endNs != null) {
            ""","start_ns":${segment.startNs},"end_ns":${segment.endNs}"""
        } else ""
        return """{"type":"Feature"$id,"geometry":{"type":"LineString","coordinates":[$coordinates]},""" +
            """"properties":{"kind":"segment","quality":"${segment.quality.code}","score":${segment.score},""" +
            """"roughness":${round2(segment.roughness)},"speed_kmh":${round2(segment.speedMps * 3.6)}$interval$obstacles}}"""
    }

    fun feature(event: RoadEvent): String =
        """{"type":"Feature","geometry":{"type":"Point","coordinates":""" +
            """[${coord(event.position.lon)},${coord(event.position.lat)}]},""" +
            """"properties":{"kind":"event","type":"${event.type.code}","peak":${round2(event.peak)},""" +
            """"speed_kmh":${round2(event.speedMps * 3.6)},"t_ns":${event.tNs}}}"""

    fun collection(features: List<String>): String =
        """{"type":"FeatureCollection","features":[${features.joinToString(",")}]}"""

    private fun coord(value: Double): String = ((value * 1e6).roundToLong() / 1e6).toString()

    private fun round2(value: Double): String = ((value * 100).roundToLong() / 100.0).toString()
}
