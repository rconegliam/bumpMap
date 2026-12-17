package com.rconegliam.bumpmap.map

internal sealed interface MapTarget {
    data class Point(val latitude: Double, val longitude: Double, val zoom: Double) : MapTarget
    data class Bounds(
        val west: Double,
        val south: Double,
        val east: Double,
        val north: Double,
        val maxZoom: Double,
    ) : MapTarget

    companion object {
        fun point(latitude: Double, longitude: Double, zoom: Double): Point? =
            if (latitude in -90.0..90.0 && longitude in -180.0..180.0) Point(latitude, longitude, zoom)
            else null

        fun bounds(values: List<Double?>?, maxZoom: Double): MapTarget? {
            if (values?.size != 4) return null
            val west = values[0] ?: return null
            val south = values[1] ?: return null
            val east = values[2] ?: return null
            val north = values[3] ?: return null
            if (west !in -180.0..east || east > 180.0 || south !in -90.0..north || north > 90.0) return null
            return if (west == east && south == north) Point(south, west, maxZoom)
                else Bounds(west, south, east, north, maxZoom)
        }
    }
}
