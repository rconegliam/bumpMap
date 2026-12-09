package com.rconegliam.bumpmap.detection

/** Associate obstacles with measured segments before either side depends on an upload block. */
internal class SummaryObservations(private val write: (String) -> Unit) {
    private val segments = ArrayDeque<PendingSegment>()
    private val events = mutableListOf<RoadEvent>()
    private var nextSegmentIndex = 0
    val pendingSegmentEndNs: Long? get() = segments.lastOrNull()?.endNs

    fun addSegment(segment: RoadSegment) {
        val pending = PendingSegment(segment, nextSegmentIndex++)
        if (segments.isEmpty()) matchEvents(pending)
        write(pending.feature())
        segments.addLast(pending)
    }

    fun addEvent(event: RoadEvent) {
        if (GeoJson.speedKmh(event.speedMps) <= MAX_PUBLIC_SPEED_KMH) events.add(event)
        write(GeoJson.feature(event))
    }

    fun advance(eventsResolvedThroughNs: Long, nextSegmentStartNs: Long) {
        while (true) {
            val segment = segments.firstOrNull() ?: break
            if (segment.endNs > eventsResolvedThroughNs) break
            finishSegment(segments.removeFirst())
        }
        if (events.isNotEmpty()) {
            val oldestNeeded = segments.firstOrNull()?.startNs ?: nextSegmentStartNs
            events.removeAll { it.tNs < oldestNeeded }
        }
    }

    fun finishPendingSegments() {
        while (segments.isNotEmpty()) finishSegment(segments.removeFirst())
    }

    private fun finishSegment(segment: PendingSegment) {
        // Append a replacement for the same measurement so a process exit can still recover it.
        if (matchEvents(segment)) write(segment.feature())
    }

    private fun matchEvents(segment: PendingSegment): Boolean =
        events.removeAll { event ->
            val matched = event.tNs in segment.startNs..segment.endNs &&
                Geo.distanceToPath(event.position, segment.measurement.points) < MAX_EVENT_DISTANCE_METERS
            if (matched) {
                when (event.type) {
                    EventType.POTHOLE -> segment.potholes++
                    EventType.SPEED_BUMP -> segment.speedBumps++
                }
            }
            matched
        }

    private class PendingSegment(val measurement: RoadSegment, val index: Int) {
        val startNs = checkNotNull(measurement.startNs)
        val endNs = checkNotNull(measurement.endNs)
        var potholes = 0
        var speedBumps = 0

        fun feature() = GeoJson.summarySegment(measurement, index, potholes, speedBumps)
    }
}
