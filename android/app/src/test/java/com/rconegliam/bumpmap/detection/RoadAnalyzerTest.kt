package com.rconegliam.bumpmap.detection

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class RoadAnalyzerTest {
    private val segments = mutableListOf<RoadSegment>()
    private val events = mutableListOf<RoadEvent>()
    private val analyzer = RoadAnalyzer(onSegment = { segments += it }, onEvent = { events += it })

    private val start = GeoPoint(-23.5110, -46.8760)
    private var tNs = 1_000_000_000L
    private var travelledM = 0.0

    /** Drives north at [speedKmh] for [seconds], feeding 100 Hz vertical acceleration from [signal]. */
    private fun drive(
        speedKmh: Double,
        seconds: Double,
        accuracyM: Double = 5.0,
        gpsAvailable: Boolean = true,
        gpsOffsetM: Double = 0.0,
        reportedSpeedKmh: Double = speedKmh,
        signal: (Double) -> Double,
    ) {
        val speed = speedKmh / 3.6
        val steps = (seconds * 100).toInt()
        val startNs = tNs
        repeat(steps) { i ->
            tNs += 10_000_000L
            travelledM += speed * 0.01
            analyzer.onVertical(tNs, signal((tNs - startNs) / 1e9))
            if (gpsAvailable && (i + 1) % 100 == 0) {
                val idealPosition = Geo.destination(start, 0.0, travelledM)
                val p = if (gpsOffsetM == 0.0) idealPosition else Geo.destination(idealPosition, 90.0, gpsOffsetM)
                analyzer.onLocation(tNs, p.lat, p.lon, reportedSpeedKmh / 3.6, 0.0, accuracyM)
            }
        }
    }

    private fun noise(amplitude: Double) = { t: Double -> amplitude * sin(2 * PI * 13 * t) }

    @Test
    fun speedAtTheLimitAndBriefExcursionsStillProduceMeasurements() {
        drive(36.0, 8.0, reportedSpeedKmh = 160.0) { 0.4 }
        analyzer.flushSegment()
        assertFalse(analyzer.measurementPaused)
        assertTrue(segments.isNotEmpty())
        val count = segments.size

        drive(36.0, 5.0, reportedSpeedKmh = 161.0) { 0.4 }
        assertFalse(analyzer.measurementPaused)
        assertEquals(count, segments.size)
        drive(36.0, 1.0) { 0.4 }
        analyzer.flushSegment()
        assertTrue(segments.size > count)
    }

    @Test
    fun confirmedGpsSpeedDiscardsSegmentsAndEventsAndBreaksTheTrace() {
        drive(36.0, 4.0) { 0.4 }
        val lastRoadFix = tNs
        drive(250.0, 5.0, reportedSpeedKmh = 250.0) { t -> if (t in 1.10..1.13) 12.0 else 0.2 }
        assertFalse(analyzer.measurementPaused)
        analyzer.flushSegment()
        val beforePause = segments.size
        assertTrue(segments.all { it.endNs!! <= lastRoadFix })

        drive(250.0, 1.0) { 0.4 }
        assertTrue(analyzer.measurementPaused)
        drive(250.0, 3.0) { 0.4 }
        assertEquals(beforePause, segments.size)
        assertTrue(events.isEmpty())

        drive(36.0, 2.0, accuracyM = 50.0) { 0.4 }
        assertTrue(analyzer.measurementPaused)
        drive(36.0, 1.0) { 0.4 }
        val resumedAt = tNs
        assertFalse(analyzer.measurementPaused)
        drive(36.0, 3.0) { 0.4 }
        analyzer.flushSegment()
        assertTrue(segments.drop(beforePause).isNotEmpty())
        assertEquals(resumedAt, segments[beforePause].startNs)
        assertTrue(segments.drop(beforePause).all { it.speedMps < 11 && it.lengthM <= 30.001 })
        assertTrue(events.isEmpty())
    }

    @Test
    fun impliedSpeedAlsoRequiresFiveSecondsOfReliableFixes() {
        drive(250.0, 8.0, accuracyM = 55.0, reportedSpeedKmh = 250.0) { 0.4 }
        assertFalse(analyzer.measurementPaused)
        drive(250.0, 5.0, reportedSpeedKmh = 36.0) { 0.4 }
        assertFalse(analyzer.measurementPaused)
        drive(250.0, 1.0, accuracyM = 55.0, reportedSpeedKmh = 36.0) { 0.4 }
        drive(250.0, 6.0, reportedSpeedKmh = 36.0) { 0.4 }
        assertFalse(analyzer.measurementPaused)
        drive(250.0, 1.0, reportedSpeedKmh = 36.0) { 0.4 }
        assertTrue(analyzer.measurementPaused)
        assertTrue(segments.isEmpty())
    }

    @Test
    fun flushesMeasuredTailAndContinuesFromTheLastPoint() {
        drive(36.0, 3.0) { 0.4 }
        assertTrue(segments.isEmpty())
        analyzer.flushSegment()
        assertEquals(20.0, segments.single().lengthM, 0.001)
        val boundary = segments.single().points.last()

        drive(36.0, 1.0) { 0.4 }
        analyzer.flushSegment()
        analyzer.flushSegment()
        assertEquals(2, segments.size)
        val finalSegment = segments.last()
        assertEquals(boundary, finalSegment.points.first())
        assertEquals(10.0, finalSegment.speedMps, 0.001)
        assertEquals(10.0, finalSegment.lengthM, 0.001)
    }

    @Test
    fun checkpointClassifiesAnImpactBeforeSealingItsSegmentWhenSamplesPause() {
        val block = mutableListOf<String>()
        val observations = SummaryObservations { block.add(it) }
        val analyzer = RoadAnalyzer(onSegment = observations::addSegment, onEvent = observations::addEvent)
        val endNs = driveThroughInitialImpact(analyzer)
        observations.advance(analyzer.eventsResolvedThroughNs, analyzer.nextSegmentStartNs)
        assertEquals(1, block.size)

        analyzer.finishEventsThrough(checkNotNull(observations.pendingSegmentEndNs), endNs + 1_000_000_000L)
        observations.finishPendingSegments()
        val features = mapFeatures(block.asSequence(), UUID.randomUUID())
        assertEquals(2, features.size)
        assertEquals(1, features.single { it.hasProperty(POTHOLE_COUNT) }.getNumberProperty(POTHOLE_COUNT).toInt())

        block.clear()
        analyzer.onVertical(endNs + 1_000_000_000L, 0.0)
        assertTrue(block.isEmpty())
    }

    @Test
    fun closingDuringAnImpactDoesNotTurnAnInitialSpikeIntoAPothole() {
        val endNs = driveThroughInitialImpact(analyzer)
        analyzer.finishEventsThrough(endNs, endNs + 50_000_000L)
        assertEquals(1, segments.size)
        assertTrue(events.isEmpty())
    }

    private fun driveThroughInitialImpact(analyzer: RoadAnalyzer): Long {
        val startNs = 1_000_000_000L
        val endNs = startNs + 1_000_000_000L
        analyzer.onLocation(startNs, start.lat, start.lon, 10.0, 0.0, 5.0)
        repeat(99) { i -> analyzer.onVertical(startNs + (i + 1) * 10_000_000L, 0.1) }
        analyzer.onVertical(endNs, 15.0)
        val end = Geo.destination(start, 0.0, 10.0)
        analyzer.onLocation(endNs, end.lat, end.lon, 10.0, 0.0, 5.0)
        analyzer.flushSegment()
        return endNs
    }

    @Test
    fun smoothRoadIsGoodAndHasNoEvents() {
        drive(40.0, 20.0, signal = noise(0.3))
        assertTrue(segments.size >= 5)
        assertTrue(segments.all { it.quality == RoadQuality.GOOD })
        assertTrue(segments.all { it.score > 80 })
        assertTrue(events.isEmpty())
    }

    @Test
    fun moderateVibrationCanStillBeGoodPavement() {
        drive(40.0, 12.0, signal = noise(1.15))
        assertTrue(segments.isNotEmpty())
        assertTrue(segments.all { it.roughness > 0.75 && it.quality == RoadQuality.GOOD && it.score >= 95 })
        assertTrue(events.isEmpty())
    }

    @Test
    fun roughRoadIsBad() {
        drive(40.0, 20.0, signal = noise(3.0))
        assertTrue(segments.isNotEmpty())
        assertTrue(segments.all { it.quality == RoadQuality.BAD })
        assertTrue(segments.all { it.score < 40 })
    }

    @Test
    fun segmentsAreAboutTwentyFiveMetresLong() {
        drive(60.0, 30.0, signal = noise(0.3))
        assertTrue(segments.all { it.lengthM in 25.0..45.0 })
        val total = segments.sumOf { it.lengthM }
        assertTrue("total $total", total > 400)
    }

    @Test
    fun noSegmentsWhenTooSlowOrBadGps() {
        drive(8.0, 30.0, signal = noise(0.3))
        drive(40.0, 20.0, accuracyM = 60.0, signal = noise(0.3))
        assertTrue(segments.isEmpty())
    }

    @Test
    fun trafficStopWithGpsDriftDoesNotChangeRatedSegment() {
        drive(36.0, 2.0) { 0.4 }
        drive(0.0, 1.0) { 1.5 }
        drive(0.0, 4.0, gpsOffsetM = 1.0) { 1.5 }
        drive(0.0, 4.0, gpsOffsetM = 3.0) { 1.5 }
        assertTrue(segments.isEmpty())

        drive(36.0, 2.0) { 0.4 }
        val segment = segments.single()
        assertEquals(RoadQuality.GOOD, segment.quality)
        assertEquals(0.4, segment.rms, 0.001)
        assertEquals(10.0, segment.speedMps, 0.001)
        assertEquals(30.0, segment.lengthM, 0.001)
        assertEquals(Geo.destination(start, 0.0, 10.0).lat, segment.points.first().lat, 1e-9)
        assertTrue(segment.points.all { abs(it.lon - start.lon) < 1e-9 })
    }

    @Test
    fun movementBeforeFirstZeroSpeedFixIsNotRated() {
        drive(36.0, 2.0) { 0.4 }
        val lastRatedPoint = Geo.destination(start, 0.0, travelledM)
        drive(18.0, 1.0, accuracyM = 8.0, reportedSpeedKmh = 0.0) { 1.5 }
        val stopPosition = Geo.destination(start, 0.0, travelledM)
        drive(0.0, 2.0, gpsOffsetM = 2.0) { 1.5 }
        drive(36.0, 3.0) { 0.4 }

        assertEquals(2, segments.size)
        val (approach, resumed) = segments
        assertEquals(lastRatedPoint, approach.points.last())
        assertEquals(10.0, approach.lengthM, 0.001)
        assertEquals(stopPosition, resumed.points.first())
        assertEquals(30.0, resumed.lengthM, 0.001)
        assertTrue(segments.all { abs(it.rms - 0.4) < 0.001 })
    }

    @Test
    fun firstZeroSpeedFixWithLateralDriftKeepsTheMeasuredApproach() {
        drive(36.0, 3.0) { 0.4 }
        val lastRatedPoint = Geo.destination(start, 0.0, travelledM)
        drive(0.0, 3.0, gpsOffsetM = 1.0) { 1.5 }

        val approach = segments.single()
        assertEquals(lastRatedPoint, approach.points.last())
        assertEquals(20.0, approach.lengthM, 0.001)
        assertEquals(0.4, approach.rms, 0.001)
    }

    @Test
    fun segmentGeometryStartsAfterUnratedMovement() {
        drive(36.0, 2.0) { 0.4 }
        drive(8.0, 4.0) { 1.5 }
        val startOfRatedMovement = Geo.destination(start, 0.0, travelledM)
        drive(36.0, 3.0) { 0.4 }

        assertEquals(2, segments.size)
        val segment = segments.last()
        assertEquals(startOfRatedMovement, segment.points.first())
        assertEquals(4, segment.points.size)
        assertEquals(30.0, segment.lengthM, 0.001)
        assertEquals(0.4, segment.rms, 0.001)
    }

    @Test
    fun sameShakeAtHigherSpeedRatesSmoother() {
        val slow = analyzer.roughness(rms = 1.0, speedMps = 20 / 3.6)
        val fast = analyzer.roughness(rms = 1.0, speedMps = 80 / 3.6)
        assertTrue(fast < slow)
    }

    @Test
    fun sharpSpikeIsPothole() {
        drive(40.0, 3.0, signal = noise(0.3))
        drive(40.0, 3.0) { t -> if (t in 1.0..1.04) 9.0 else if (t in 1.04..1.08) -7.0 else 0.0 }
        drive(40.0, 3.0, signal = noise(0.3))
        assertEquals(listOf(EventType.POTHOLE), events.map { it.type })
    }

    @Test
    fun lightSharpJoltIsNotAPothole() {
        drive(40.0, 3.0) { 0.0 }
        drive(40.0, 3.0) { t -> if (t in 1.0..1.04) 5.5 else 0.0 }
        assertTrue(events.isEmpty())
    }

    @Test
    fun slowHeaveIsSpeedBump() {
        drive(20.0, 3.0, signal = noise(0.3))
        drive(20.0, 3.0) { t -> if (t in 1.0..1.5) 3.0 * sin(2 * PI * (t - 1.0)) else 0.0 }
        drive(20.0, 3.0, signal = noise(0.3))
        assertEquals(listOf(EventType.SPEED_BUMP), events.map { it.type })
        assertTrue(events.single().peak > 1.45)
    }

    @Test
    fun gentleHeaveIsNotASpeedBump() {
        drive(20.0, 3.0) { 0.0 }
        drive(20.0, 3.0) { t -> if (t in 1.0..1.5) 1.7 * sin(2 * PI * (t - 1.0)) else 0.0 }
        assertTrue(events.isEmpty())
    }

    @Test
    fun separatedSharpJoltsDoNotCountAsSustainedHeave() {
        drive(25.0, 3.0) { 0.0 }
        drive(25.0, 3.0) { t ->
            when (t) {
                in 1.1..1.14 -> 9.0
                in 1.46..1.50 -> -9.0
                else -> 0.0
            }
        }
        assertEquals(EventType.POTHOLE, events.single().type)
    }

    @Test
    fun frontAndRearWheelsCountAsOneBump() {
        val heave = { t: Double -> if (t in 1.0..1.5) 3.0 * sin(2 * PI * (t - 1.0)) else 0.0 }
        drive(15.0, 3.0, signal = noise(0.3))
        drive(15.0, 3.0) { t -> heave(t) + heave(t - 0.6) }
        assertEquals(1, events.size)
    }

    @Test
    fun noEventsWhenStopped() {
        drive(0.0, 3.0) { t -> if (t in 1.0..1.04) 9.0 else 0.0 }
        assertTrue(events.isEmpty())
    }

    @Test
    fun brakingAfterJoltKeepsPotholeAtItsOnsetSpeed() {
        drive(10.0, 3.0) { 0.0 }
        drive(5.0, 2.0) { t -> if (t in 0.8..0.84) 9.0 else 0.0 }
        val event = events.single()
        assertEquals(EventType.POTHOLE, event.type)
        assertEquals(10 / 3.6, event.speedMps, 0.001)
    }

    @Test
    fun ignoresJoltsDuringGpsOutageAndResumesAfterFreshFix() {
        drive(40.0, 3.0) { 0.0 }
        drive(40.0, 4.0, gpsAvailable = false) { t -> if (t in 2.3..2.34) 9.0 else 0.0 }
        assertTrue(events.isEmpty())

        drive(40.0, 3.0) { t -> if (t in 1.5..1.54) 9.0 else 0.0 }
        assertEquals(EventType.POTHOLE, events.single().type)
    }

    @Test
    fun discardsCandidateIfFixExpiresBeforeClassification() {
        drive(40.0, 3.0) { 0.0 }
        drive(40.0, 3.0, gpsAvailable = false) { t -> if (t in 1.8..1.84) 9.0 else 0.0 }
        assertTrue(events.isEmpty())
    }

    @Test
    fun discardsCandidateIfGpsAccuracyDegradesBeforeClassification() {
        drive(40.0, 3.0) { 0.0 }
        drive(40.0, 1.0, accuracyM = 60.0) { t -> if (t in 0.8..0.84) 9.0 else 0.0 }
        drive(40.0, 0.1, gpsAvailable = false) { 0.0 }
        val recoveredPosition = Geo.destination(start, 0.0, travelledM)
        analyzer.onLocation(tNs, recoveredPosition.lat, recoveredPosition.lon, 40 / 3.6, 0.0, 5.0)
        drive(40.0, 1.0) { 0.0 }
        assertTrue(events.isEmpty())
    }

    @Test
    fun eventPositionStaysAtJoltWhenNextFixArrivesBeforeClassification() {
        drive(40.0, 3.0, signal = noise(0.3))
        drive(40.0, 3.0) { t -> if (t in 1.5..1.54) 9.0 else 0.0 }
        val event = events.single()
        val expectedM = 40 / 3.6 * 4.5
        val actualM = Geo.distanceM(start, event.position)
        assertEquals(expectedM, actualM, 0.1)
    }

    @Test
    fun scoreAndQualityThresholds() {
        assertEquals(100, analyzer.score(0.1))
        assertEquals(100, analyzer.score(0.75))
        assertEquals(99, analyzer.score(0.76))
        assertEquals(0, analyzer.score(5.0))
        assertEquals(RoadQuality.GOOD, analyzer.quality(0.89))
        assertEquals(RoadQuality.FAIR, analyzer.quality(0.90))
        assertEquals(RoadQuality.FAIR, analyzer.quality(1.29))
        assertEquals(RoadQuality.POOR, analyzer.quality(1.30))
        assertEquals(RoadQuality.POOR, analyzer.quality(1.89))
        assertEquals(RoadQuality.BAD, analyzer.quality(1.90))
    }
}
