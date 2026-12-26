package com.ciallo.hyperbackground

/** A session-local record of a successful native search material write. */
internal class HomeSearchStamp(
    private val view: Any,
    private val drawable: Any,
    private val night: Boolean,
    private val density: Float,
) {
    fun matches(view: Any, background: Any?, night: Boolean, density: Float): Boolean =
        this.view === view && drawable === background && this.night == night && this.density == density
}

// The image must cover every pixel with fully opaque content. Other layers
// still need a separate overlay, including GIF, video and zoomed-out images.
internal fun canMergeHomeScrim(
    slot: String, opaque: Boolean, opacity: Int, blur: Boolean, zoom: Int, brightness: Int,
): Boolean = slot == BackgroundContract.HOME && opaque && opacity == 100 && !blur &&
    zoom >= 100 && brightness == BackgroundContract.BRIGHTNESS_DEFAULT

internal val transparentHostNames = setOf(
    "main_content_scrollable_container",
    "springbacklayout",
    "scroll_headers",
    "nestedheaderlayout",
    "header_view",
    // Clear only the AppManager list host so wallpaper remains visible while row backgrounds stay intact.
    "app_manager_list_view",
    "springback_layout",
    "anim_view",
    "top_view",
    "functions_container",
)

// Includes the current node. Passing the remaining depth down the tree
// preserves the six-node search rule even when a row is recycled.
internal fun homeSearchSpan(parent: Int, named: Boolean, type: String): Int =
    if (named || type.contains("SearchModeStubView") || type.contains("SearchActionModeView")) 6
    else if (parent > 0) parent - 1 else 0

// Session-local. Recycled rows still get their current parent properties.
internal class HomeResourceNames {
    class Entry(val name: String) {
        val search = isSearchName(name)
        val host = name in transparentHostNames
    }
    private var owner: Any? = null
    private val entries = HashMap<Int, Entry>()
    inline fun lookup(resources: Any, id: Int, resolve: () -> String?): Entry? {
        if (owner !== resources) {
            entries.clear()
            owner = resources
        }
        entries[id]?.let { return it }
        val name = resolve() ?: return null
        return Entry(name).also { if (entries.size < 256) entries[id] = it }
    }
}

internal fun isSearchName(value: String): Boolean {
    val name = value.lowercase()
    return when (name) {
        "search_mode_stub", "search_container", "search_panel", "search_view", "search_bar" -> true
        else -> name.contains("search_src_text") || name.contains("search_edit_text") ||
            name.contains("miuix_appcompat_search") || name.contains("inputarea")
    }
}

internal object SimSelection {
    const val VIEW = "com.android.phone.settings.sim.RatioSimImageView"

    // Only the selected icon has a background. The parent already blurs the wallpaper.
    fun tint(group: String, night: Boolean): Int? = when (group) {
        "default_voice", "default_data" -> if (night) 0xAF0B111D.toInt() else 0x94F5F9FF.toInt()
        else -> null
    }
}
