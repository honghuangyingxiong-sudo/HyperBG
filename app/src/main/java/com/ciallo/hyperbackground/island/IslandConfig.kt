// SPDX-License-Identifier: AGPL-3.0-or-later
// Width/spacing resource names, defaults and ranges adapted from HyperChanger (btm_m).
package com.ciallo.hyperbackground.island

import android.content.SharedPreferences

internal const val WIDTH_ENABLED = "hyperbg_island_width_enabled"
internal const val BIG_WIDTH = "hyperbg_island_big_width_dp"
internal const val SMALL_WIDTH = "hyperbg_island_small_width_dp"
internal const val SPACING_ENABLED = "hyperbg_island_spacing_enabled"
internal const val SPACING = "hyperbg_island_spacing_dp"
internal const val BIG_DEFAULT = 108
internal const val SMALL_DEFAULT = 34
internal val BIG_RANGE = 108..190
internal val SMALL_RANGE = 1..100
internal val SPACING_RANGE = -10..50

internal data class IslandConfig(
    val widthEnabled: Boolean = false,
    val big: Int = BIG_DEFAULT,
    val small: Int = SMALL_DEFAULT,
    val spacingEnabled: Boolean = false,
    val spacing: Int = 0,
) {
    fun write(editor: SharedPreferences.Editor): SharedPreferences.Editor = editor
        .putBoolean(WIDTH_ENABLED, widthEnabled)
        .putInt(BIG_WIDTH, big.coerceIn(BIG_RANGE))
        .putInt(SMALL_WIDTH, small.coerceIn(SMALL_RANGE))
        .putBoolean(SPACING_ENABLED, spacingEnabled)
        .putInt(SPACING, spacing.coerceIn(SPACING_RANGE))

    companion object {
        fun read(prefs: SharedPreferences) = IslandConfig(
            prefs.getBoolean(WIDTH_ENABLED, false),
            prefs.getInt(BIG_WIDTH, BIG_DEFAULT).coerceIn(BIG_RANGE),
            prefs.getInt(SMALL_WIDTH, SMALL_DEFAULT).coerceIn(SMALL_RANGE),
            prefs.getBoolean(SPACING_ENABLED, false),
            prefs.getInt(SPACING, 0).coerceIn(SPACING_RANGE),
        )
    }
}
