package com.ciallo.hyperbackground

import org.junit.Assert.*
import org.junit.Test

class SettingsSurfaceTest {
    @Test fun searchReuseRequiresSameViewDrawableThemeAndDensity() {
        val view = Any()
        val bg = Any()
        val stamp = HomeSearchStamp(view, bg, false, 3f)
        assertTrue(stamp.matches(view, bg, false, 3f))
        assertFalse(stamp.matches(Any(), bg, false, 3f))
        assertFalse(stamp.matches(view, Any(), false, 3f))
        assertFalse(stamp.matches(view, null, false, 3f))
        assertFalse(stamp.matches(view, bg, true, 3f))
        assertFalse(stamp.matches(view, bg, false, 3.5f))
    }

    @Test fun onlyVoiceAndDataSelectionUseTheTranslucentTint() {
        for (name in listOf("default_voice", "default_data")) {
            val light = SimSelection.tint(name, false)!!
            val dark = SimSelection.tint(name, true)!!
            assertTrue(light ushr 24 in 100..205)
            assertTrue(dark ushr 24 in 100..205)
            assertTrue((light and 0xffffff) > (dark and 0xffffff))
        }
        for (name in listOf("default_sms", "sim_1", "sim_2", "default", "")) {
            assertNull(SimSelection.tint(name, false))
            assertNull(SimSelection.tint(name, true))
        }
    }
}
