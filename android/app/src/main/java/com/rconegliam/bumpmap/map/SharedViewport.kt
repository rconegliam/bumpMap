package com.rconegliam.bumpmap.map

private val MAX_VIEWPORT_SPAN = 1.0 + Math.ulp(180.0)

internal fun sharedViewportBbox(west: Double, south: Double, east: Double, north: Double): String? {
    if (west !in -180.0..180.0 || east !in -180.0..180.0 ||
        south !in -90.0..90.0 || north !in -90.0..90.0 ||
        east <= west || north <= south ||
        east - west > MAX_VIEWPORT_SPAN || north - south > MAX_VIEWPORT_SPAN
    ) return null
    return "$west,$south,$east,$north"
}
