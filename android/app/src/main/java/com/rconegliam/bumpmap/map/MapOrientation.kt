package com.rconegliam.bumpmap.map

import androidx.annotation.StringRes
import com.rconegliam.bumpmap.R

internal enum class MapOrientation(val key: String, @StringRes val label: Int) {
    FREE("free", R.string.map_orientation_free),
    NORTH_UP("north-up", R.string.map_orientation_north);

    val allowsRotation: Boolean get() = this == FREE

    companion object {
        fun fromPreference(key: String?): MapOrientation = entries.firstOrNull { it.key == key } ?: FREE
    }
}
