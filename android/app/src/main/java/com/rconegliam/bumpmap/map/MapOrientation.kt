package com.rconegliam.bumpmap.map

import androidx.annotation.StringRes
import com.rconegliam.bumpmap.R
import org.maplibre.android.location.modes.CameraMode

internal enum class MapOrientation(val key: String, @StringRes val label: Int) {
    FREE("free", R.string.map_orientation_free),
    NORTH_UP("north-up", R.string.map_orientation_north),
    CAR_UP("car-up", R.string.map_orientation_car);

    val allowsRotation: Boolean get() = this == FREE

    @CameraMode.Mode
    fun cameraMode(follow: Boolean, hasHeading: Boolean): Int = when {
        this == CAR_UP && hasHeading -> if (follow) CameraMode.TRACKING_GPS else CameraMode.NONE_GPS
        follow -> CameraMode.TRACKING
        else -> CameraMode.NONE
    }

    companion object {
        fun fromPreference(key: String?): MapOrientation = entries.firstOrNull { it.key == key } ?: FREE
    }
}
