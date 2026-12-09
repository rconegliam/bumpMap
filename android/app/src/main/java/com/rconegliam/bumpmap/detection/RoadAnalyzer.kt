package com.rconegliam.bumpmap.detection

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Turns vertical acceleration (gravity removed, ~100 Hz) and GPS fixes into rated road segments
 * and detected potholes / speed bumps. Not thread-safe: call from one thread.
 */
class RoadAnalyzer(
    private val config: DetectionConfig = DetectionConfig(),
    private val onSegment: (RoadSegment) -> Unit,
    private val onEvent: (RoadEvent) -> Unit,
) {
    private var lastFix: GeoPoint? = null
    private var lastFixNs = 0L
    private var speedMps = Double.NaN
    private var bearingDeg = Double.NaN
    private var stoppedAt: GeoPoint? = null
    private var lastReliableFix: GeoPoint? = null
    private var lastReliableFixNs = 0L
    private var highSpeedSinceNs: Long? = null
    private val pendingMeasurements = ArrayList<() -> Unit>()
    internal var measurementPaused = false
        private set

    private val segmentPoints = ArrayList<GeoPoint>()
    private var segmentStartNs = 0L
    private var segmentEndNs = 0L
    private var segmentLengthM = 0.0
    private var segmentSumSquares = 0.0
    private var segmentSamples = 0
    private var segmentSpeedSum = 0.0
    private var segmentSpeedCount = 0
    private var intervalSumSquares = 0.0
    private var intervalSamples = 0

    private val lowPassRc = 1.0 / (2 * PI * config.lowPassHz)
    private var lowPass = 0.0
    private var lastSampleNs = Long.MIN_VALUE

    private var eventCandidate: EventCandidate? = null
    private var refractoryUntilNs = Long.MIN_VALUE
    private var closedEventsThroughNs = Long.MIN_VALUE

    /** No future event can start at or before this timestamp. */
    internal val eventsResolvedThroughNs: Long
        get() = max(closedEventsThroughNs, eventCandidate?.let { it.startNs - 1 } ?: lastSampleNs)

    /** Lower bound for a segment that the analyzer may still emit. */
    internal val nextSegmentStartNs: Long
        get() = if (segmentPoints.isEmpty()) lastFixNs else segmentStartNs

    fun onVertical(tNs: Long, verticalAcc: Double) {
        if (measurementPaused) return
        if (highSpeedSinceNs != null) {
            if (tNs - lastReliableFixNs <= config.maxFixGapNs) {
                pendingMeasurements.add { measureVertical(tNs, verticalAcc) }
            }
        } else {
            measureVertical(tNs, verticalAcc)
        }
    }

    private fun measureVertical(tNs: Long, verticalAcc: Double) {
        val dtNs = if (lastSampleNs == Long.MIN_VALUE) 0L else (tNs - lastSampleNs).coerceIn(0L, MAX_SAMPLE_GAP_NS)
        lastSampleNs = tNs
        val dtS = dtNs / 1e9
        val alpha = if (dtNs == 0L) 1.0 else dtS / (lowPassRc + dtS)
        lowPass += alpha * (verticalAcc - lowPass)
        val highPass = verticalAcc - lowPass

        intervalSumSquares += verticalAcc * verticalAcc
        intervalSamples++
        detectEvent(tNs, dtNs, highPass)
    }

    /** Pass NaN for values the fix does not have. */
    fun onLocation(tNs: Long, lat: Double, lon: Double, speedMps: Double, bearingDeg: Double, accuracyM: Double) {
        val point = GeoPoint(lat, lon)
        val reliable = accuracyM in 0.0..config.maxAccuracyM
        val gapNs = tNs - lastReliableFixNs
        val previous = lastReliableFix?.takeIf { reliable && gapNs in 1..config.maxFixGapNs }
        val impliedSpeed = previous?.let { Geo.distanceM(it, point) / (gapNs / 1e9) }
        lastReliableFix = point.takeIf { reliable }
        lastReliableFixNs = tNs
        val fast = reliable && ((speedMps.isFinite() && speedMps > HIGH_SPEED_MPS) ||
            (impliedSpeed != null && impliedSpeed > HIGH_SPEED_MPS))
        val slow = reliable && !fast && (speedMps.isFinite() || impliedSpeed != null)

        if (measurementPaused) {
            if (!slow) return
            measurementPaused = false
        }

        if (highSpeedSinceNs != null && previous == null) {
            clearPendingMeasurements()
            breakMeasurement()
        }
        if (fast) {
            val since = highSpeedSinceNs ?: tNs.also { highSpeedSinceNs = it }
            if (tNs - since >= HIGH_SPEED_DURATION_NS) {
                clearPendingMeasurements()
                breakMeasurement()
                measurementPaused = true
            } else {
                pendingMeasurements.add { measureLocation(tNs, point, speedMps, bearingDeg, accuracyM) }
            }
            return
        }
        pendingMeasurements.forEach { it() }
        clearPendingMeasurements()
        measureLocation(tNs, point, speedMps, bearingDeg, accuracyM)
    }

    private fun clearPendingMeasurements() {
        pendingMeasurements.clear()
        highSpeedSinceNs = null
    }

    private fun breakMeasurement() {
        endSegment()
        lastFix = null
        speedMps = Double.NaN
        stoppedAt = null
        eventCandidate = null
        lastSampleNs = Long.MIN_VALUE
        lowPass = 0.0
        intervalSumSquares = 0.0
        intervalSamples = 0
    }

    private fun measureLocation(tNs: Long, point: GeoPoint, speedMps: Double, bearingDeg: Double, accuracyM: Double) {
        val sumSquares = intervalSumSquares
        val samples = intervalSamples
        intervalSumSquares = 0.0
        intervalSamples = 0
        if (accuracyM !in 0.0..config.maxAccuracyM) {
            lastFix = null
            this.speedMps = Double.NaN
            stoppedAt = null
            eventCandidate = null
            endSegment()
            return
        }
        val fixGapNs = tNs - lastFixNs
        val previous = lastFix?.takeIf { fixGapNs in 1..config.maxFixGapNs }
        if (previous == null || fixGapNs > config.maxExtrapolationNs) eventCandidate = null
        val speed = when {
            !speedMps.isNaN() -> speedMps
            previous != null -> Geo.distanceM(previous, point) / (fixGapNs / 1e9)
            else -> Double.NaN
        }
        this.speedMps = speed
        this.bearingDeg = bearingDeg
        lastFix = point
        lastFixNs = tNs

        if (previous == null) {
            endSegment()
            stoppedAt = point.takeIf { speedMps == 0.0 }
            return
        }
        val stop = stoppedAt
        if (speedMps == 0.0) {
            if (stop != null && Geo.distanceM(stop, point) <= accuracyM) return
            // A changed position on the first zero-speed fix can be braking distance.
            if (stop != null || point != previous) endSegment()
            stoppedAt = point
            return
        }
        stoppedAt = null
        val segmentStart = segmentPoints.lastOrNull() ?: stop ?: previous
        val distance = Geo.distanceM(segmentStart, point)
        if (distance == 0.0) return
        if (!speed.isFinite() || speed < config.minSegmentSpeedMps) {
            // Keep the measured approach without drawing a line across unrated movement.
            endSegment()
            return
        }
        if (segmentPoints.isEmpty()) {
            segmentPoints.add(segmentStart)
            segmentStartNs = tNs - fixGapNs
        }
        segmentPoints.add(point)
        segmentEndNs = tNs
        segmentLengthM += distance
        segmentSumSquares += sumSquares
        segmentSamples += samples
        segmentSpeedSum += speed
        segmentSpeedCount++
        if (segmentLengthM >= config.segmentLengthM) endSegment()
    }

    /** Publish the measured tail at a summary boundary without resetting GPS or sensor state. */
    internal fun flushSegment() = endSegment()

    /** Close an upload boundary even if the sensor paused before delivering the last sample. */
    internal fun finishEventsThrough(tNs: Long, elapsedNs: Long) {
        closedEventsThroughNs = max(closedEventsThroughNs, tNs)
        val candidate = eventCandidate?.takeIf { it.startNs <= tNs } ?: return
        // A spike alone can still turn out to be a speed bump before the window ends.
        val endNs = candidate.startNs + config.eventWindowNs
        if (elapsedNs >= endNs) finishEvent(candidate, max(lastSampleNs, endNs))
        else eventCandidate = null
    }

    private fun endSegment() {
        publishSegment()
        segmentPoints.clear()
        segmentLengthM = 0.0
        segmentSumSquares = 0.0
        segmentSamples = 0
        segmentSpeedSum = 0.0
        segmentSpeedCount = 0
    }

    private fun publishSegment() {
        if (segmentSpeedCount == 0 || segmentSamples < config.minSegmentSamples) return
        val meanSpeed = segmentSpeedSum / segmentSpeedCount
        val rms = sqrt(segmentSumSquares / segmentSamples)
        val roughness = roughness(rms, meanSpeed)
        onSegment(
            RoadSegment(
                points = segmentPoints.toList(),
                lengthM = segmentLengthM,
                speedMps = meanSpeed,
                rms = rms,
                roughness = roughness,
                score = score(roughness),
                quality = quality(roughness),
                startNs = segmentStartNs,
                endNs = segmentEndNs,
            ),
        )
    }

    fun roughness(rms: Double, speedMps: Double): Double =
        rms * (config.referenceSpeedMps / max(speedMps, config.minSegmentSpeedMps)).pow(config.speedExponent)

    fun score(roughness: Double): Int =
        pavementScore(roughness, config.scoreBestRoughness, config.scoreWorstRoughness)

    fun quality(roughness: Double): RoadQuality = when {
        roughness < config.goodBelow -> RoadQuality.GOOD
        roughness < config.fairBelow -> RoadQuality.FAIR
        roughness < config.poorBelow -> RoadQuality.POOR
        else -> RoadQuality.BAD
    }

    /**
     * A jolt opens a short window. A speed bump lifts the whole car: the low-passed signal stays high
     * for a while. A pothole is a sharp spike that the low-pass filter mostly removes.
     */
    private fun detectEvent(tNs: Long, dtNs: Long, highPass: Double) {
        if (tNs <= closedEventsThroughNs) return
        val fix = lastFix
        val fixAgeNs = tNs - lastFixNs
        if (fix == null || fixAgeNs !in 0..config.maxExtrapolationNs) {
            eventCandidate = null
            return
        }
        val candidate = eventCandidate ?: run {
            if (!speedMps.isFinite() || speedMps < config.minEventSpeedMps) return
            if (tNs < refractoryUntilNs) return
            if (abs(highPass) < config.potholeHighPass && abs(lowPass) < config.bumpLowPass) return
            // Anchor the event when the jolt starts, before a newer fix can move its position.
            val position = if (bearingDeg.isNaN() || fixAgeNs == 0L) fix
                else Geo.destination(fix, bearingDeg, speedMps * fixAgeNs / 1e9)
            EventCandidate(tNs, position, speedMps).also { eventCandidate = it }
        }
        candidate.maxHighPass = max(candidate.maxHighPass, abs(highPass))
        candidate.maxLowPass = max(candidate.maxLowPass, abs(lowPass))
        if (abs(lowPass) >= config.bumpLowPass) {
            val aboveSinceNs = candidate.lowPassAboveSinceNs?.takeIf { dtNs < MAX_SAMPLE_GAP_NS } ?: tNs
            candidate.lowPassAboveSinceNs = aboveSinceNs
            candidate.longestLowPassAboveNs = max(candidate.longestLowPassAboveNs, tNs - aboveSinceNs)
        } else {
            candidate.lowPassAboveSinceNs = null
        }
        if (tNs - candidate.startNs >= config.eventWindowNs) finishEvent(candidate, tNs)
    }

    private fun finishEvent(candidate: EventCandidate, tNs: Long) {
        val type = when {
            candidate.longestLowPassAboveNs >= config.bumpMinDurationNs && candidate.speedMps <= config.maxBumpSpeedMps ->
                EventType.SPEED_BUMP
            candidate.maxHighPass >= config.potholeHighPass -> EventType.POTHOLE
            else -> null
        }
        eventCandidate = null
        if (type == null) return
        refractoryUntilNs = tNs + config.refractoryNs
        val peak = if (type == EventType.SPEED_BUMP) candidate.maxLowPass else candidate.maxHighPass
        onEvent(RoadEvent(type, candidate.startNs, candidate.position, candidate.speedMps, peak))
    }

    private class EventCandidate(val startNs: Long, val position: GeoPoint, val speedMps: Double) {
        var maxHighPass = 0.0
        var maxLowPass = 0.0
        var lowPassAboveSinceNs: Long? = null
        var longestLowPassAboveNs = 0L
    }

    private companion object {
        const val MAX_SAMPLE_GAP_NS = 100_000_000L
        const val HIGH_SPEED_MPS = 160 / 3.6
        const val HIGH_SPEED_DURATION_NS = 5_000_000_000L
    }
}
