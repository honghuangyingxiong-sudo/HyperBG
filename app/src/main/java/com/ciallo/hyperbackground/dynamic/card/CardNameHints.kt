package com.ciallo.hyperbackground.dynamic.card

import com.ciallo.hyperbackground.render.RenderCore

/** Only immutable class/resource names are shared. A recycled View's surface can change. */
internal object CardNameHints {
    const val NEGATIVE_CLASS = 1
    const val NEGATIVE_ID = 2
    const val CARD_CLASS = 4
    const val ROUND_RECT = 8

    private const val CAPACITY = 256
    private val cache = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) =
            size > CAPACITY
    }

    @Synchronized
    fun flags(name: String): Int = cache.getOrPut(name) {
        val native = RenderCore.nameFlags(name)
        if (native < 0) portable(name) else native
    }

    // "badge" excludes classes only. show_app_badge_card is a full notification card.
    private val negative = arrayOf(
        "icon", "avatar", "button", "switch", "checkbox", "radio",
        "divider", "indicator", "progress", "seekbar", "loading", "tab", "chip",
        "dot", "thumb", "cursor", "handle", "scrim", "mask", "ripple",
        "toast", "tooltip", "snackbar", "bubble", "arrow", "shadow",
    )

    fun portable(name: String): Int {
        val lower = name.lowercase()
        var result = when {
            negative.any { lower.contains(it) } -> NEGATIVE_CLASS or NEGATIVE_ID
            lower.contains("badge") -> NEGATIVE_CLASS
            else -> 0
        }
        if (lower.contains("cardview") || lower.contains("smoothframelayout") ||
            lower.contains("roundrectdrawable")) result = result or CARD_CLASS
        if (lower.contains("roundrect")) result = result or ROUND_RECT
        return result
    }
}
