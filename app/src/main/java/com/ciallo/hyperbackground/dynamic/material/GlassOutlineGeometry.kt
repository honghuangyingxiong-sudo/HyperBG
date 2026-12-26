package com.ciallo.hyperbackground.dynamic.material

import kotlin.math.abs

/** Allocation-free geometry for the native glass outline, independent of previous card identity. */
internal class GlassOutlineGeometry {
    var width = 0f
        private set
    var height = 0f
        private set
    var radius = 0f
        private set
    var topInset = 0f
        private set
    private var visibleHeight = 0f
    private var topRounded = false
    private var bottomRounded = false
    private var initialized = false

    fun update(w: Float, h: Float, r: Float, top: Boolean, bottom: Boolean): Boolean {
        val safeRadius = r.coerceAtLeast(0f).coerceAtMost(w / 2f)
            .let { if (top && bottom) it.coerceAtMost(h / 2f) else it }
        // Subpixel subtraction of two scrolling Y coordinates can change height by an ULP.
        // Ignore that noise, but never ignore a corner-state change at identical dimensions.
        if (initialized && abs(w - width) < 0.01f && abs(h - visibleHeight) < 0.01f &&
            safeRadius == radius && top == topRounded && bottom == bottomRounded
        ) return false
        initialized = true
        width = w
        visibleHeight = h
        radius = safeRadius
        topRounded = top
        bottomRounded = bottom
        val extension = 2f * safeRadius
        topInset = if (top) 0f else extension
        height = h + topInset + if (bottom) 0f else extension
        return true
    }

    // Android's native round-rect outline can express exactly this one case.
    // Compare the live rect too, because update() ignores tiny scrolling errors.
    fun canUseRoundRect(home: Boolean, known: Boolean, w: Float, h: Float): Boolean =
        home && known && initialized && topRounded && bottomRounded && radius > 0f &&
            w == width && h == height && w == w.toInt().toFloat() && h == h.toInt().toFloat()

    // The shader still needs an entire rounded outline on cropped cards.
    // Express only the inner outline as a round rect. Keep the caller's path
    // on the outside, including its edge antialiasing and the cut-off side.
    fun canUseExtendedOutline(home: Boolean, known: Boolean, w: Float, h: Float): Boolean =
        home && known && initialized && (!topRounded || !bottomRounded) && radius > 0f &&
            w == width && h == visibleHeight && w == w.toInt().toFloat() &&
            h == h.toInt().toFloat() && height == height.toInt().toFloat() &&
            topInset == topInset.toInt().toFloat() &&
            ((!topRounded && !bottomRounded) || h >= 2f * radius)

    // Never round an animated coordinate, even by a fraction of a pixel.
    fun canPositionAt(x: Float, y: Float): Boolean =
        initialized && x == x.toInt().toFloat() && y == y.toInt().toFloat() &&
            x < (Int.MAX_VALUE - width.toInt()).toFloat() &&
            y < (Int.MAX_VALUE - height.toInt()).toFloat()

    fun reset() { initialized = false }
}
