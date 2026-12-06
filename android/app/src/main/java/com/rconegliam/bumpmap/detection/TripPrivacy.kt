package com.rconegliam.bumpmap.detection

internal const val TRIP_PRIVACY_DISTANCE_M = 200.0

internal class TripPrivacy(private val observations: SummaryObservations) {
    private val segments = ArrayDeque<BufferedSegment>()
    private val events = mutableListOf<RoadEvent>()
    private var measuredM = 0.0
    private var latestEndNs = Long.MIN_VALUE

    val pendingSegmentEndNs: Long?
        get() = segments.lastOrNull { measuredM - it.endM >= TRIP_PRIVACY_DISTANCE_M }?.endNs

    fun addSegment(segment: RoadSegment) {
        val startNs = checkNotNull(segment.startNs)
        val endNs = checkNotNull(segment.endNs)
        if (startNs < latestEndNs || endNs <= startNs) return
        latestEndNs = endNs
        val startM = measuredM
        measuredM += segment.lengthM
        if (startM >= TRIP_PRIVACY_DISTANCE_M) segments.addLast(BufferedSegment(segment, startNs, endNs, measuredM))
    }

    fun addEvent(event: RoadEvent) {
        events.add(event)
    }

    fun finish() {
        advance(Long.MAX_VALUE, Long.MAX_VALUE)
        segments.clear()
        events.clear()
    }

    fun advance(eventsResolvedThroughNs: Long, nextSegmentStartNs: Long) {
        while (true) {
            val segment = segments.firstOrNull() ?: break
            if (measuredM - segment.endM < TRIP_PRIVACY_DISTANCE_M || segment.endNs > eventsResolvedThroughNs) break
            segments.removeFirst()
            events.removeAll { event ->
                val matched = event.tNs > segment.startNs && event.tNs < segment.endNs &&
                    Geo.distanceToPath(event.position, segment.measurement.points) < MAX_EVENT_DISTANCE_METERS
                if (matched) observations.addEvent(event)
                matched
            }
            observations.addSegment(segment.measurement)
            observations.advance(Long.MAX_VALUE, Long.MAX_VALUE)
        }
        val oldestNeeded = segments.firstOrNull()?.startNs ?: nextSegmentStartNs
        events.removeAll { it.tNs < oldestNeeded }
    }

    private data class BufferedSegment(
        val measurement: RoadSegment,
        val startNs: Long,
        val endNs: Long,
        val endM: Double,
    )
}
