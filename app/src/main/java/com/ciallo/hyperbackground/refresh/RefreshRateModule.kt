// SPDX-License-Identifier: AGPL-3.0-or-later
// Adapted from HyperChanger (btm_m), OthersHooks.installMiSettingsHooks.
package com.ciallo.hyperbackground.refresh

import android.util.Log
import com.ciallo.hyperbackground.BackgroundContract
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

internal const val MORE_FPS_KEY = "hyperbg_mi_settings_show_more_fps"

/** The original HyperChanger fpsList override, scoped to Xiaomi Settings only. */
class RefreshRateModule : XposedModule() {
    private var installed = false

    override fun onPackageLoaded(param: PackageLoadedParam) {
        if (param.packageName == BackgroundContract.PACKAGE_MI_SETTINGS) install(param.defaultClassLoader, "loaded")
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName == BackgroundContract.PACKAGE_MI_SETTINGS) install(param.classLoader, "ready")
    }

    @Synchronized
    private fun install(loader: ClassLoader, stage: String) {
        if (installed) return
        runCatching {
            val prefs = getRemotePreferences(BackgroundContract.PREFS)
            val enabled = prefs.getBoolean(MORE_FPS_KEY, false)
            log(Log.INFO, TAG, "v36 entry stage=$stage package=${BackgroundContract.PACKAGE_MI_SETTINGS} enabled=$enabled")
            if (!enabled) return
            val target = loader.loadClass("miui.util.FeatureParser")
                .getDeclaredMethod("getIntArray", String::class.java)
            check(Modifier.isStatic(target.modifiers) && target.returnType == IntArray::class.java) {
                "Unexpected FeatureParser.getIntArray signature"
            }
            runCatching { deoptimize(target) }
            val reported = AtomicBoolean(false)
            hook(target)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("hyperbg:mi-settings-fps")
                .intercept { chain ->
                    if (chain.getArg(0) == "fpsList") {
                        val rates = intArrayOf(240, 185, 165, 144, 120, 90, 60, 30, 10)
                        if (reported.compareAndSet(false, true)) {
                            log(Log.INFO, TAG, "v36 fpsList replaced: ${rates.joinToString()}")
                        }
                        rates
                    } else {
                        chain.proceed()
                    }
                }
            installed = true
            log(Log.INFO, TAG, "v36 installed FeatureParser.getIntArray")
        }.onFailure { error -> log(Log.WARN, TAG, "v36 setup failed stage=$stage", error) }
    }

    private companion object { const val TAG = "HyperBGRefresh" }
}
