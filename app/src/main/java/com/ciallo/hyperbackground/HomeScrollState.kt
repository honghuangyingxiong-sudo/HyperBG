package com.ciallo.hyperbackground

/** Last native thumb layout. Never reuse a position across views or invalid ranges. */
internal class HomeScrollState {
    private var offset = 0
    private var extent = 0
    private var width = 0
    private var height = 0
    private var direction = 0

    fun reset() { extent = 0 }

    fun samePosition(y: Int, range: Int, w: Int, h: Int, dir: Int): Boolean =
        extent > 0 && offset == y && extent == range && width == w && height == h && direction == dir

    fun remember(y: Int, range: Int, w: Int, h: Int, dir: Int) {
        offset = y
        extent = if (w > 0 && h > 0 && range > 0) range else 0
        width = w
        height = h
        direction = dir
    }

    companion object {
        fun target(id: String?, settingsHome: Boolean): Boolean =
            settingsHome && id == "main_settings_scrollBar"

        fun idle(invisible: Boolean, attached: Boolean, pressed: Boolean, hovered: Boolean): Boolean =
            invisible && attached && !pressed && !hovered
    }
}
