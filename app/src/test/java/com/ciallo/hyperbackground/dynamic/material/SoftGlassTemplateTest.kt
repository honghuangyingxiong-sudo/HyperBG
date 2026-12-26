package com.ciallo.hyperbackground.dynamic.material

import com.ciallo.hyperbackground.appearance.SoftGlassParams
import org.junit.Assert.*
import org.junit.Test

class SoftGlassTemplateTest {
    private val config = SoftGlassParams(
        softLight = -50.0, saturation = 25.0, brightness = 25.0, darker = 50.0,
        edgeThickness = 25.0, reflection = 25.0, directionalLightIntensity = -50.0,
        refraction = 50.0, backgroundSaturation = 0.125, backgroundBrightness = -0.75, burn = 0.5,
    )

    @Test fun portableKeepsEveryChannelIncludingNeutralTintAndInnerLayer() {
        val cache = SoftGlassTemplate { _, _ -> fail("native unavailable"); null }
        val actual = cache.copyFor(config, false)
        val expected = floatArrayOf(
            0f, 2f, .5f, .8f, .075f, 1.25f, .375f, .3f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 0f, 1.36f, 1f, 72f, 3.8f, 100f, 1000f, 1.2f,
            .75f, -.4f, .6f, -.8f, .9f, 1.2f, 1f, 1.1764706f, 4.5f,
            .125f, -.75f, .5f, 0f, 0f, 0f, 0f, 0f, 0f,
        )
        assertArrayEquals(expected, actual, 0f)
    }

    @Test fun alternatingThemesReuseTwoTemplatesWithoutSharingVendorArrays() {
        var builds = 0
        val cache = SoftGlassTemplate { values, highlight ->
            builds++
            SoftGlassTemplate.portable(values, highlight)
        }
        val light = cache.copyFor(config, true)
        light[11] = 1f
        light[24] = 0f
        val dark = config.copy(highlight = false)
        val other = cache.copyFor(dark, true)
        assertEquals(0f, other[24], 0f)
        assertEquals(0f, other[28], 0f)
        val fresh = cache.copyFor(config.copy(), true)
        assertNotSame(light, fresh)
        assertEquals(0f, fresh[11], 0f)
        assertEquals(.75f, fresh[24], 0f)
        assertEquals(2, builds)
        cache.copyFor(config.copy(burn = -0.5), true)
        cache.copyFor(dark, true)
        assertEquals(4, builds)
    }

    @Test fun initialFallbackCanUpgradeAndFailedNativeResultsKeepTheOldAppearance() {
        var builds = 0
        val cache = SoftGlassTemplate { _, _ ->
            builds++
            null
        }
        val initial = cache.copyFor(config, false)
        assertEquals(0, builds)
        assertArrayEquals(initial, cache.copyFor(config, true), 0f)
        assertEquals(1, builds)
        val invalid = SoftGlassTemplate { _, _ -> FloatArray(41) }
        assertArrayEquals(initial, invalid.copyFor(config, true), 0f)
    }
}
