package com.rconegliam.bumpmap.map

import com.rconegliam.bumpmap.detection.Geo
import com.rconegliam.bumpmap.detection.GeoPoint
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

internal class DrivingHeading {
    private var anchor: GeoPoint? = null
    private var anchorAccuracyM = 0f
    private var latestTimeNs = Long.MIN_VALUE
    private var bearing: Float? = null

    fun update(point: GeoPoint, timeNs: Long, accuracyM: Float, gpsBearing: Float?): Float? {
        if (timeNs <= latestTimeNs) return bearing
        latestTimeNs = timeNs
        val previous = anchor
        if (gpsBearing != null || previous == null ||
            Geo.distanceM(previous, point) > maxOf(1f, accuracyM, anchorAccuracyM)
        ) {
            bearing = gpsBearing ?: previous?.let { course(it, point) } ?: bearing
            anchor = point
            anchorAccuracyM = accuracyM
        }
        return bearing
    }

    private fun course(from: GeoPoint, to: GeoPoint): Float {
        val fromLat = Math.toRadians(from.lat)
        val toLat = Math.toRadians(to.lat)
        val deltaLon = Math.toRadians(to.lon - from.lon)
        val east = sin(deltaLon) * cos(toLat)
        val north = cos(fromLat) * sin(toLat) - sin(fromLat) * cos(toLat) * cos(deltaLon)
        return ((Math.toDegrees(atan2(east, north)) + 360) % 360).toFloat()
    }
}
