package com.rconegliam.bumpmap.map

import androidx.annotation.StringRes
import com.rconegliam.bumpmap.R
import org.maplibre.android.location.modes.CameraMode

internal enum class MapOrientation(val key: String, @StringRes val label: Int) {
    FREE("free", R.string.map_orientation_free),
    NORTH_UP("north-up", R.string.map_orientation_north),
    HEADING_UP("heading-up", R.string.map_orientation_heading);

    fun cameraMode(follow: Boolean): Int = when {
        !follow -> CameraMode.NONE
        this == HEADING_UP -> CameraMode.TRACKING_GPS
        else -> CameraMode.TRACKING
    }

    fun allowsRotation(follow: Boolean): Boolean = when (this) {
        FREE -> true
        NORTH_UP -> false
        HEADING_UP -> !follow
    }

    companion object {
        fun fromPreference(key: String?): MapOrientation = entries.firstOrNull { it.key == key } ?: FREE
    }
}
