package com.ciallo.hyperbackground

import com.ciallo.hyperbackground.dynamic.material.GlassOutlineGeometry
import org.junit.Assert.*
import org.junit.Test

class HomeGlassDrawTest {
    private val g = GlassOutlineGeometry()

    @Test fun nativeBoundsUseOnlyExactHomePixels() {
        g.update(1128f, 395f, 48f, true, true)
        assertTrue(g.canPositionAt(36f, 13f))
        assertTrue(g.canPositionAt(36f, -97f))
        assertFalse(g.canPositionAt(36.125f, 13f))
        assertFalse(g.canPositionAt(36f, -0.01f))
        assertFalse(g.canPositionAt(Float.NaN, 13f))
        assertFalse(g.canPositionAt(36f, Float.MAX_VALUE))
    }

    @Test fun offsetDoesNotChangeVisibleExtentOrRoundedEdges() {
        for (top in listOf(false,true)) for (bottom in listOf(false,true)) {
            g.update(1128f, 320f, 48f, top, bottom)
            assertEquals(!top || !bottom, g.canUseExtendedOutline(true,true,1128f,320f))
            assertEquals(top && bottom, g.canUseRoundRect(true,true,1128f,320f))
            assertEquals(320f, g.height - g.topInset - (if (bottom) 0f else 96f), 0f)
        }
    }

    @Test fun keepExactPathForUnknownOrFractionalGroups() {
        g.update(1128f, 320f, 48f, false, true)
        assertFalse(g.canUseExtendedOutline(false,true,1128f,320f))
        assertFalse(g.canUseExtendedOutline(true,false,1128f,320f))
        assertFalse(g.canUseExtendedOutline(true,true,1128f,320.001f))
        assertFalse(g.canUseExtendedOutline(true,true,1127.9999f,320f))
        g.update(1128f, 320f, 48.25f, false, true)
        assertFalse(g.canUseExtendedOutline(true,true,1128f,320f))
        g.update(1128f, 8f, 48f, false, true)
        assertFalse(g.canUseExtendedOutline(true,true,1128f,8f))
        g.update(1128f, 8f, 48f, false, false)
        assertTrue(g.canUseExtendedOutline(true,true,1128f,8f))
        g.reset()
        assertFalse(g.canUseExtendedOutline(true,true,1128f,8f))
    }
}
