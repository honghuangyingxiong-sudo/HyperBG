package com.ciallo.hyperbackground

import java.lang.ref.WeakReference

/** Main thread. Never retain account text, image pixels or an Activity. */
internal class AccountRow {
    private var lastView: WeakReference<Any>? = null
    private var lastImage: WeakReference<Any>? = null
    private var lastGeneration = 0

    fun delivered(view: Any, bitmap: Any, generation: Int) {
        if (lastView?.get() !== view) lastView = WeakReference(view)
        if (lastImage?.get() !== bitmap) lastImage = WeakReference(bitmap)
        lastGeneration = generation
    }

    fun unchanged(view: Any, bitmap: Any, generation: Int) =
        lastView?.get() === view && lastImage?.get() === bitmap && lastGeneration == generation

    companion object {
        fun refresh(loggedIn: Boolean, binding: Boolean, attached: Boolean) =
            loggedIn && !binding && attached

        fun summary(text: CharSequence?, expected: CharSequence?, color: Int, expectedColor: Int) =
            text is String && expected is String && text.isNotEmpty() && text == expected && color == expectedColor

        fun right(text: CharSequence?, invisible: Boolean) =
            invisible && text is String && text.isEmpty()

        // Never compare large images, and let the host resize any non-native avatar.
        fun size(w: Int, h: Int, imageWidth: Int, imageHeight: Int, target: Int) =
            target in 1..192 && w == target && h == target && imageWidth == target && imageHeight == target
    }
}