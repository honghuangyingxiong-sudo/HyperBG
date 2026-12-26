package com.ciallo.hyperbackground.mydevice

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import com.ciallo.hyperbackground.appearance.APPEARANCE_SLOT_DEVICE
import com.ciallo.hyperbackground.appearance.DEVICE_BG_SYSTEM
import com.ciallo.hyperbackground.appearance.SettingsAppearanceSources
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.Executors

/** Read the current home wallpaper in Settings' process, never the lock screen or live wallpaper. */
internal object StaticHomeWallpaper {
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val requests = WeakHashMap<View, Int>()
    private var next = 0
    // Access only from the single worker.
    private var cachedId = -1
    private var cached: Bitmap? = null

    fun request(context: Context, target: View, result: (Bitmap?) -> Unit) {
        val token = ++next
        requests[target] = token
        val ref = WeakReference(target)
        val app = context.applicationContext
        executor.execute {
            val bitmap = runCatching {
                val wm = WallpaperManager.getInstance(app)
                if (wm.wallpaperInfo != null) {
                    cached = null; cachedId = -1
                    return@runCatching null
                }
                val id = wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
                if (id > 0 && id == cachedId && cached != null) return@runCatching cached
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)?.use {
                    BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, bounds); Unit
                } ?: return@runCatching null
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1800) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val loaded = wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)?.use {
                    BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, opts)
                }
                if (wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM) != id || wm.wallpaperInfo != null) return@runCatching null
                cachedId = id
                cached = loaded
                loaded
            }.onFailure { Log.w("HyperBGReference", "Home wallpaper unavailable; retaining system fallback", it) }.getOrNull()
            main.post {
                val view = ref.get() ?: return@post
                if (requests[view] == token) result(bitmap)
            }
        }
    }
    fun cancel(view: View) { requests.remove(view) }
}

internal fun cosSolidCard(context: Context, radius: Float): GradientDrawable = GradientDrawable().apply {
    cornerRadius = radius
    val night = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
    // Native shader mode uses a translucent surface, not the opaque wallpaper-mode fallback.
    setColor(if (usesNativeDeviceBackground(context)) {
        if (night) 0x30ffffff else 0xb3ffffff.toInt()
    } else {
        if (night) 0xff202124.toInt() else 0xffffffff.toInt()
    })
}

internal fun usesNativeDeviceBackground(context: Context): Boolean =
    SettingsAppearanceSources.query(context, APPEARANCE_SLOT_DEVICE).deviceBackgroundMode == DEVICE_BG_SYSTEM
