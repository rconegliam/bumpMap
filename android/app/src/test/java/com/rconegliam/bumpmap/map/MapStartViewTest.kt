package com.rconegliam.bumpmap.map

import org.junit.Assert.assertEquals
import org.junit.Test

class MapStartViewTest {
    private val saved = MapStartView(-30.03, -51.23, 11.5)

    @Test fun currentLocationTakesPriorityOverSavedView() {
        assertEquals(MapStartView(-3.12, -60.02, 14.0), MapStartView.choose(-3.12 to -60.02, saved))
    }

    @Test fun fallBackToSavedViewWhenLocationIsUnavailable() {
        assertEquals(saved, MapStartView.choose(null, saved))
        assertEquals(saved, MapStartView.choose(Double.NaN to -60.0, saved))
    }

    @Test fun noUsableLocationOrSavedViewStartsAtBrazilOverview() {
        val brazil = MapStartView(-14.0, -54.0, 2.3)
        assertEquals(brazil, MapStartView.choose(null, null))
        assertEquals(brazil, MapStartView.choose(null, saved.copy(zoom = Double.NaN)))
    }
}
