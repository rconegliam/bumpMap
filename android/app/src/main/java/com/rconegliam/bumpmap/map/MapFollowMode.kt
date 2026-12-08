package com.rconegliam.bumpmap.map

internal enum class MapFollowMode {
    INITIAL, FOLLOWING, FREE;

    val isFollowing: Boolean get() = this == FOLLOWING

    fun explore(): MapFollowMode = FREE

    fun followGps(): MapFollowMode = FOLLOWING

    fun onRecordingStarted(): MapFollowMode = if (this == INITIAL) FOLLOWING else this
}
