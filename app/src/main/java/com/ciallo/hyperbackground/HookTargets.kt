package com.ciallo.hyperbackground

// LSPosed may retain selections made with an older APK. Never let these packages
// fall through to generic activity hooks, or offer them as working background targets.
internal fun isRetiredScope(pkg: String): Boolean = when (pkg) {
    "com.miui.gallery", "com.hyper.gallery.plugin", "com.miui.mediaeditor" -> true
    else -> false
}

internal fun acceptsBackgroundHooks(pkg: String): Boolean = when (pkg) {
    "com.android.systemui", "miui.systemui.plugin", "com.android.camera" -> false
    else -> !isRetiredScope(pkg)
}
