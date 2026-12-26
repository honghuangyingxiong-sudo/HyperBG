// SPDX-License-Identifier: AGPL-3.0-or-later
// Width dimension pipeline adapted from HyperChanger (btm_m), HyperSystemUiModule.
// Spacing calculation adapted from HyperIsland (1812z, btm_m), MIT.
package com.ciallo.hyperbackground.island

import android.content.SharedPreferences
import android.content.res.Resources
import android.content.res.AssetManager
import android.util.SparseIntArray
import java.util.WeakHashMap
import android.util.Log
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule

/** One instance per SystemUI process, owned by the existing SignalModule entry. */
internal class IslandDimensionHooks(private val module: XposedModule) {
    private val installed = HashSet<String>()
    private val reported = HashSet<String>()

    // Resource names are independent of density/configuration. Keep caches per
    // asset manager (not globally per id), with weak keys and bounded entries.
    private val entryCache = WeakHashMap<AssetManager, SparseIntArray>()

    private fun entryKind(resources: Resources, id: Int): Int {
        val assets = resources.assets
        synchronized(entryCache) {
            val cache = entryCache.getOrPut(assets) { SparseIntArray() }
            val cached = cache.get(id, -1)
            if (cached >= 0) return cached
            val name = runCatching { resources.getResourceEntryName(id) }.getOrNull() ?: return 0
            val kind = when (name) {
                "big_island_min_width" -> 1
                "small_island_width" -> 2
                "island_space" -> 3
                else -> 0
            }
            if (cache.size() >= 2048) cache.clear()
            cache.put(id, kind)
            return kind
        }
    }

    @Synchronized
    fun install(preferences: SharedPreferences, packageName: String) {
        val config = IslandConfig.read(preferences)
        report("v35 entry package=$packageName config=$config")
        if (!config.widthEnabled && (!config.spacingEnabled || config.spacing == 0)) return
        // Same Resources entry points and original-result-first flow as HyperChanger.
        for (name in listOf("getDimension", "getDimensionPixelSize", "getDimensionPixelOffset")) {
            if (name in installed) continue
            runCatching {
                val method = Resources::class.java.getMethod(name, Int::class.javaPrimitiveType!!)
                module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("hyperbg:island:original:$name")
                    .intercept { chain ->
                        val original = chain.proceed()
                        val resources = chain.thisObject as? Resources ?: return@intercept original
                        val id = chain.getArg(0) as? Int ?: return@intercept original
                        val kind = entryKind(resources, id)
                        if (kind == 0) return@intercept original
                        val entry = when (kind) {
                            1 -> "big_island_min_width"
                            2 -> "small_island_width"
                            else -> "island_space"
                        }
                        runCatching {
                            val density = resources.displayMetrics.density
                            if (!density.isFinite() || density <= 0f) return@runCatching original
                            val originalPx = (original as? Number)?.toFloat() ?: return@runCatching original
                            val originalDp = originalPx / density
                            val current = IslandConfig.read(preferences)
                            val dp = when (entry) {
                                "big_island_min_width" -> current.takeIf { it.widthEnabled }?.big?.toFloat()
                                "small_island_width" -> current.takeIf { it.widthEnabled }?.small?.toFloat()
                                "island_space" -> current.takeIf { it.spacingEnabled && it.spacing != 0 }
                                    ?.let { (originalDp + it.spacing).coerceAtLeast(0f) }
                                else -> null
                            }
                            if (dp == null) return@runCatching original
                            val px = dp * density
                            val first = synchronized(reported) { reported.add(entry) }
                            if (first) report("v35 native dimension $entry id=${id.toString(16)} $originalDp dp -> $dp dp")
                            if (name == "getDimension") px else (px + 0.5f).toInt()
                        }.getOrDefault(original)
                    }
                installed.add(name)
                report("v35 installed $name")
            }.onFailure { report("v35 install failed $name: ${it.javaClass.simpleName}: ${it.message}") }
        }
        report("v35 installed=${installed.size}/3 package=$packageName")
    }

    private fun report(message: String) {
        Log.i("HyperBGIsland", message)
        runCatching { module.log(Log.INFO, "HyperBGIsland", message) }
    }
}
