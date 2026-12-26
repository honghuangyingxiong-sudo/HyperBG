package com.ciallo.hyperbackground

import com.ciallo.hyperbackground.dynamic.material.GlassOutlineGeometry
import org.junit.Assert.*
import org.junit.Test

class HomeRenderTest {
    @Test fun useOneClipOnlyForCompleteNativeCardsOnSettingsHome() {
        val shape = GlassOutlineGeometry()
        fun eligible(w: Float = 1128f, h: Float = 384f, top: Boolean = true,
                     bottom: Boolean = true, known: Boolean = true, home: Boolean = true): Boolean {
            shape.update(w, h, 48f, top, bottom)
            return shape.canUseRoundRect(home, known, w, h)
        }
        assertTrue(eligible())
        assertFalse(eligible(home = false))
        assertFalse(eligible(known = false))
        assertFalse(eligible(bottom = false))
        assertFalse(eligible(top = false))
        assertFalse(eligible(w = 1127.75f))
        assertTrue(eligible())
        // The previous shape is cached within 0.01px. Don't lose the native
        // path for a fractional rect even if the cached size was integral.
        assertFalse(eligible(h = 384.005f))
        assertTrue(eligible())
    }

    @Test fun preserveIndependentScrimForAlphaZoomBlurAndBrightness() {
        fun merge(slot: String = "home", opaque: Boolean = true, opacity: Int = 100,
                  blur: Boolean = false, zoom: Int = 100, brightness: Int = 100) =
            canMergeHomeScrim(slot, opaque, opacity, blur, zoom, brightness)
        assertTrue(merge())
        assertTrue(merge(zoom = 155))
        assertFalse(merge("global"))
        assertFalse(merge("device"))
        assertFalse(merge(opaque = false))
        assertFalse(merge(opacity = 92))
        assertFalse(merge(blur = true))
        assertFalse(merge(zoom = 95))
        assertFalse(merge(brightness = 80))
    }
}
