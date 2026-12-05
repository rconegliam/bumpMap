package com.rconegliam.bumpmap.map

internal enum class MapFollowMode {
    INITIAL, FOLLOWING, FREE;

    val isFollowing: Boolean get() = this == FOLLOWING

    fun toggle(): MapFollowMode = if (isFollowing) FREE else FOLLOWING

    fun onRecordingStarted(): MapFollowMode = if (this == INITIAL) FOLLOWING else this
}
