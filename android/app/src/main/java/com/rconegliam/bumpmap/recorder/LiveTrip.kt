package com.rconegliam.bumpmap.recorder

import com.rconegliam.bumpmap.detection.RoadEvent
import com.rconegliam.bumpmap.detection.RoadSegment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class LiveTrip(
    val segments: List<RoadSegment> = emptyList(),
    val events: List<RoadEvent> = emptyList(),
)

internal class LiveTripBuffer(private val limit: Int = 1_000) {
    private val segments = ArrayDeque<RoadSegment>()
    private val events = ArrayDeque<RoadEvent>()

    fun add(segment: RoadSegment) = segments.appendRecent(segment)
    fun add(event: RoadEvent) = events.appendRecent(event)

    fun snapshot() = LiveTrip(segments.toList(), events.toList())

    private fun <T> ArrayDeque<T>.appendRecent(item: T) {
        if (size == limit) removeFirst()
        addLast(item)
    }
}

internal object LiveTripState {
    private val mutableTrip = MutableStateFlow(LiveTrip())
    val trip = mutableTrip.asStateFlow()

    fun publish(trip: LiveTrip) {
        mutableTrip.value = trip
    }
}
