package com.rconegliam.bumpmap.map

import kotlin.math.cos
import kotlin.math.log2

internal fun drivingZoom(width: Double, latitude: Double): Double =
    log2(40_075_016.686 * cos(Math.toRadians(latitude.coerceIn(-85.0, 85.0))) * width / (512 * 500))
