package com.ciallo.hyperbackground.dynamic.material

import com.ciallo.hyperbackground.appearance.SoftGlassParams
import com.ciallo.hyperbackground.render.RenderCore

/** Two immutable, untinted templates. A vendor setter may keep or mutate its copy. */
internal class SoftGlassTemplate(private val compile: (FloatArray, Boolean) -> FloatArray?) {
    private class Entry(val config: SoftGlassParams, val ready: Boolean, val token: FloatArray)
    private var first: Entry? = null
    private var second: Entry? = null

    // Called only for new/reset materials. Do not run JNI when a card merely moves.
    @Synchronized
    fun copyFor(config: SoftGlassParams, ready: Boolean): FloatArray {
        val recent = first
        if (recent != null && recent.ready == ready && recent.config == config) return recent.token.clone()
        val prior = second
        val entry = if (prior != null && prior.ready == ready && prior.config == config) {
            prior
        } else {
            val values = floatArrayOf(
                config.softLight.toFloat(), config.saturation.toFloat(), config.brightness.toFloat(),
                config.darker.toFloat(), config.edgeThickness.toFloat(), config.reflection.toFloat(),
                config.directionalLightIntensity.toFloat(), config.refraction.toFloat(),
                config.backgroundSaturation.toFloat(), config.backgroundBrightness.toFloat(), config.burn.toFloat(),
            )
            val native = if (ready) compile(values, config.highlight) else null
            val token = native?.takeIf { it.size == 42 } ?: portable(values, config.highlight)
            Entry(config, ready, token)
        }
        second = recent
        first = entry
        return entry.token.clone()
    }

    companion object {
        private val shared = SoftGlassTemplate { values, highlight -> RenderCore.glass(values, highlight) }

        fun copyFor(config: SoftGlassParams): FloatArray = shared.copyFor(config, RenderCore.isReady())

        /** v174 Bionics token. Preserve Float operation order, including the zero-base channels. */
        @JvmStatic
        fun portable(values: FloatArray, highlight: Boolean): FloatArray {
            fun scale(base: Float, index: Int) = base * (1f + values[index] / 100f)

            // 11..14 stay clear until the optional per-view tint, 15..16 suppress the white layer.
            return floatArrayOf(
                0f, 2f, .5f, .8f, scale(.15f, 0), (1f + values[1] / 100f).coerceIn(.5f, 1.5f),
                scale(.3f, 2), scale(.2f, 3), 0f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f, 0f, 1.36f, 1f, 72f, 3.8f,
                scale(80f, 4), 1000f, 1.2f, if (highlight) scale(.6f, 5) else 0f,
                -.4f, .6f, -.8f, if (highlight) scale(1.8f, 6) else 0f, 1.2f, 1f,
                1.1764706f, scale(3f, 7), values[8], values[9], values[10], 0f, 0f, 0f, 0f, 0f, 0f,
            )
        }
    }
}
