package com.rconegliam.bumpmap.detection

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

internal const val MAX_EVENT_DISTANCE_METERS = 18.0

object Geo {
    private const val EARTH_RADIUS_M = 6_371_000.0
    private const val METERS_PER_DEGREE = 111_195.0

    internal fun distanceToPath(point: GeoPoint, path: List<GeoPoint>): Double {
        val longitudeScale = METERS_PER_DEGREE * cos(Math.toRadians(point.lat))
        fun x(position: GeoPoint) = ((position.lon - point.lon + 540) % 360 - 180) * longitudeScale
        fun y(position: GeoPoint) = (position.lat - point.lat) * METERS_PER_DEGREE
        return path.zipWithNext { a, b -> distanceToSegment(x(a), y(a), x(b), y(b)) }
            .minOrNull() ?: Double.POSITIVE_INFINITY
    }

    /** Distance from the origin to a segment in local planar coordinates. */
    internal fun distanceToSegment(ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val lengthSquared = dx * dx + dy * dy
        val fraction = if (lengthSquared == 0.0) 0.0
            else (-(ax * dx + ay * dy) / lengthSquared).coerceIn(0.0, 1.0)
        return hypot(ax + fraction * dx, ay + fraction * dy)
    }

    fun distanceM(a: GeoPoint, b: GeoPoint): Double {
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    fun destination(from: GeoPoint, bearingDeg: Double, distanceM: Double): GeoPoint {
        val delta = distanceM / EARTH_RADIUS_M
        val theta = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(from.lat)
        val lon1 = Math.toRadians(from.lon)
        val lat2 = asin(sin(lat1) * cos(delta) + cos(lat1) * sin(delta) * cos(theta))
        val lon2 = lon1 + atan2(sin(theta) * sin(delta) * cos(lat1), cos(delta) - sin(lat1) * sin(lat2))
        return GeoPoint(Math.toDegrees(lat2), Math.toDegrees(lon2))
    }
}
