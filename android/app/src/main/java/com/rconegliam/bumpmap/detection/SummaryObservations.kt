package com.rconegliam.bumpmap.detection

/** Associate obstacles with measured segments before either side depends on an upload block. */
internal class SummaryObservations(private val write: (String) -> Unit) {
    private val segments = ArrayDeque<RoadSegment>()
    private val events = mutableListOf<RoadEvent>()

    fun addSegment(segment: RoadSegment) {
        segments.addLast(segment)
    }

    fun addEvent(event: RoadEvent) {
        events.add(event)
        write(GeoJson.feature(event))
    }

    fun advance(eventsResolvedThroughNs: Long, nextSegmentStartNs: Long) {
        while (true) {
            val segment = segments.firstOrNull() ?: break
            if (checkNotNull(segment.endNs) > eventsResolvedThroughNs) break
            segments.removeFirst()
            writeSegment(segment)
        }
        if (events.isNotEmpty()) {
            val oldestNeeded = segments.firstOrNull()?.startNs ?: nextSegmentStartNs
            events.removeAll { it.tNs < oldestNeeded }
        }
    }

    private fun writeSegment(segment: RoadSegment) {
        val interval = checkNotNull(segment.startNs)..checkNotNull(segment.endNs)
        var potholes = 0
        var speedBumps = 0
        events.removeAll { event ->
            val matched = event.tNs in interval &&
                Geo.distanceToPath(event.position, segment.points) < MAX_EVENT_DISTANCE_METERS
            if (matched) {
                when (event.type) {
                    EventType.POTHOLE -> potholes++
                    EventType.SPEED_BUMP -> speedBumps++
                }
            }
            matched
        }
        write(GeoJson.feature(segment, potholes, speedBumps))
    }
}
