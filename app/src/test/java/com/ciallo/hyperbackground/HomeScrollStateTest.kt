package com.ciallo.hyperbackground

import org.junit.Assert.*
import org.junit.Test

class HomeScrollStateTest {
    private val mark = HomeScrollState()
    private fun same(y: Int = 0, range: Int = 1540, w: Int = 24, h: Int = 2100, rtl: Int = 0) =
        mark.samePosition(y, range, w, h, rtl)

    @Test fun onlyUnchangedPositionAfterSuccessfulUpdateQualifies() {
        assertFalse(same())
        mark.remember(0, 1540, 24, 2100, 0)
        assertTrue(same())
        assertFalse(same(y = 1))
        assertFalse(same(range = 1541))
        assertFalse(same(w = 26))
        assertFalse(same(h = 2101))
        assertFalse(same(rtl = 1))
        mark.remember(8, 1540, 24, 2100, 0)
        assertFalse(same())
        assertTrue(same(y = 8))
    }

    @Test fun invalidOrRemovedLayoutsCannotReuseOldCoordinates() {
        for ((w,h,r) in listOf(Triple(0,2100,1500), Triple(24,0,1500), Triple(24,2100,0))) {
            mark.remember(0,1540,24,2100,0)
            mark.remember(0,r,w,h,0)
            assertFalse(same())
            assertFalse(same(range = r, w = w, h = h))
        }
        mark.remember(0,1540,24,2100,0)
        mark.reset()
        assertFalse(same())
    }

    @Test fun excludeSearchOtherScreensAndInteractiveUpdates() {
        assertTrue(HomeScrollState.target("main_settings_scrollBar", true))
        assertFalse(HomeScrollState.target("search_result_scrollBar", true))
        assertFalse(HomeScrollState.target("main_settings_scrollBar", false))
        assertFalse(HomeScrollState.target(null, true))
        assertTrue(HomeScrollState.idle(true, true, false, false))
        assertFalse(HomeScrollState.idle(false, true, false, false))
        assertFalse(HomeScrollState.idle(true, false, false, false))
        assertFalse(HomeScrollState.idle(true, true, true, false))
        assertFalse(HomeScrollState.idle(true, true, false, true))
    }
}
