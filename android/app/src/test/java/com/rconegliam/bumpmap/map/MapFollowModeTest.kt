package com.rconegliam.bumpmap.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapFollowModeTest {
    @Test
    fun buttonTogglesFollowingOnAndOff() {
        val following = MapFollowMode.INITIAL.toggle()
        assertTrue(following.isFollowing)
        val free = following.toggle()
        assertFalse(free.isFollowing)
        assertEquals(following, free.toggle())
    }

    @Test
    fun recordingAutoFollowsOnlyBeforeTheUserOptsOut() {
        val following = MapFollowMode.INITIAL.onRecordingStarted()
        assertTrue(following.isFollowing)
        assertEquals(following, following.onRecordingStarted())
        val free = following.toggle()
        assertEquals(free, free.onRecordingStarted())
    }
}
