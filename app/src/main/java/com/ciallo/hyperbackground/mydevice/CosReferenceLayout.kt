package com.ciallo.hyperbackground.mydevice

import android.graphics.RenderEffect
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Shared My Device wallpaper layer; the existing optional grid remains independent. */
internal object CosReferenceLayout {
    private class Session(val layer: FrameLayout, val image: ImageView, val native: View) {
        var grid: WeakReference<Any>? = null
        var span: Int = 0
        var wallpaperStatus: Boolean? = null
        fun remove() {
            StaticHomeWallpaper.cancel(image)
            (layer.parent as? ViewGroup)?.removeView(layer)
            restoreGrid()
        }
        fun restoreGrid() {
            grid?.get()?.let { manager -> runCatching { manager.javaClass.getMethod("setSpanCount", Int::class.javaPrimitiveType!!).invoke(manager, span) } }
            grid = null
            span = 0
        }
    }
    private val sessions = WeakHashMap<Any, Session>()

    fun apply(fragment: Any, root: View, followWallpaper: Boolean, enableGrid: Boolean) {
        if (!followWallpaper && !enableGrid) {
            clear(fragment)
            return
        }
        val native = findBackground(fragment, root) ?: return
        val parent = native.parent as? FrameLayout ?: return
        var session = sessions[fragment]
        if (session == null || session.native !== native || session.layer.parent !== parent) {
            session?.remove()
            val layer = FrameLayout(root.context).apply {
                visibility = View.INVISIBLE
                isClickable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            val image = ImageView(root.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setRenderEffect(RenderEffect.createBlurEffect(dp(28).toFloat(), dp(28).toFloat(), Shader.TileMode.CLAMP))
            }
            layer.addView(image, FrameLayout.LayoutParams(-1, -1))
            layer.addView(View(root.context).apply { setBackgroundColor(if (root.isNight()) 0xa0000000.toInt() else 0x9affffff.toInt()) }, FrameLayout.LayoutParams(-1, -1))
            parent.addView(layer, parent.indexOfChild(native) + 1, FrameLayout.LayoutParams(-1, -1))
            session = Session(layer, image, native)
            sessions[fragment] = session
        }
        val active = session ?: return
        if (followWallpaper) {
            StaticHomeWallpaper.request(root.context, active.image) { bitmap ->
                if (active.layer.parent === parent) {
                    active.image.setImageBitmap(bitmap)
                    active.layer.visibility = if (bitmap == null) View.INVISIBLE else View.VISIBLE
                    val ready = bitmap != null
                    if (active.wallpaperStatus != ready) {
                        android.util.Log.i("HyperBGReference", "Home wallpaper layer ready=$ready")
                        active.wallpaperStatus = ready
                    }
                }
            }
        } else {
            StaticHomeWallpaper.cancel(active.image)
            active.layer.visibility = View.INVISIBLE
            active.image.setImageDrawable(null)
        }
        // Only touch an already-native grid with a recognized adapter. Keep vendor span lookup.
        if (enableGrid) {
            root.post { if (active.layer.parent === parent) runCatching { applyGrid(root, active) } }
        } else {
            active.restoreGrid()
        }
    }

    fun clear(fragment: Any) { sessions.remove(fragment)?.remove() }

    private fun findBackground(fragment: Any, root: View): View? {
        var type: Class<*>? = fragment.javaClass
        while (type != null) {
            val current = type
            val found = runCatching { current.getDeclaredField("mBgEffectView").apply { isAccessible = true }.get(fragment) as? View }.getOrNull()
            if (found != null) return found
            type = current.superclass
        }
        val id = root.resources.getIdentifier("bgEffectView", "id", root.context.packageName)
        return if (id != 0) root.findViewById<View>(id) else null
    }

    private fun applyGrid(root: View, session: Session) {
        if (session.grid?.get() != null) return
        val id = root.resources.getIdentifier("device_params", "id", root.context.packageName)
        val params = if (id != 0) root.findViewById<View>(id) ?: root else root
        fun scan(view: View): Boolean {
            val adapter = runCatching { view.javaClass.getMethod("getAdapter").invoke(view) }.getOrNull()
            if (adapter?.javaClass?.name == "com.android.settings.device.DeviceInfoAdapter") {
                val manager = runCatching { view.javaClass.getMethod("getLayoutManager").invoke(view) }.getOrNull() ?: return false
                val count = runCatching { manager.javaClass.getMethod("getSpanCount").invoke(manager) as Int }.getOrNull() ?: return false
                if (count != 1) return true
                val lookup = runCatching { manager.javaClass.getMethod("getSpanSizeLookup").invoke(manager) }.getOrNull() ?: return false
                // Custom lookup may rely on the original span count; do not risk breaking it.
                if (!lookup.javaClass.name.endsWith("DefaultSpanSizeLookup")) return false
                manager.javaClass.getMethod("setSpanCount", Int::class.javaPrimitiveType!!).invoke(manager, 2)
                session.grid = WeakReference(manager)
                session.span = count
                return true
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) if (scan(view.getChildAt(i))) return true
            return false
        }
        scan(params)
    }
}
