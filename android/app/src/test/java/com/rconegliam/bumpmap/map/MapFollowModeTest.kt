package com.rconegliam.bumpmap.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapFollowModeTest {
    @Test
    fun controlsExplicitlyChooseExploreOrFollow() {
        val following = MapFollowMode.INITIAL.followGps()
        assertTrue(following.isFollowing)
        val free = following.explore()
        assertFalse(free.isFollowing)
        assertEquals(following, free.followGps())
    }

    @Test
    fun recordingAutoFollowsOnlyBeforeTheUserOptsOut() {
        val following = MapFollowMode.INITIAL.onRecordingStarted()
        assertTrue(following.isFollowing)
        assertEquals(following, following.onRecordingStarted())
        val free = following.explore()
        assertEquals(free, free.onRecordingStarted())
    }

    @Test
    fun exploringBeforeRecordingAlsoDisablesAutoFollow() {
        val free = MapFollowMode.INITIAL.explore()
        assertEquals(MapFollowMode.FREE, free)
        assertEquals(free, free.onRecordingStarted())
    }
}
