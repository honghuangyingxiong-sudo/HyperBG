package com.ciallo.hyperbackground.signal

import android.util.Log
import com.ciallo.hyperbackground.island.IslandDimensionHooks
import com.ciallo.hyperbackground.BackgroundContract
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam

/** Deliberately isolated from all background and settings hooks. */
class SignalModule : XposedModule() {
    // This entry is created in every scoped process. Only SystemUI needs the caches.
    private val islandHooks by lazy { IslandDimensionHooks(this) }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        val pkg = param.packageName
        if (pkg != "com.android.systemui" && pkg != "miui.systemui.plugin") return
        // HyperChanger installs dimensions for both packages, without isFirstPackage filtering.
        report("v35 island entry package=$pkg first=${param.isFirstPackage}")
        runCatching {
            islandHooks.install(getRemotePreferences(BackgroundContract.PREFS), pkg)
        }.onFailure { report("v35 island setup failed", it) }
        if (!param.isFirstPackage || pkg != "com.android.systemui") return
        report("v11 SystemUI entry reached")
        runCatching {
            val prefs = getRemotePreferences(BackgroundContract.PREFS)
            val enabled = prefs.getBoolean(KEY_SIGNAL_PORT_ENABLED, false)
            val mobile = prefs.getBoolean(KEY_HIDE_MOBILE_DATA_ACTIVITY, false)
            val wifi = prefs.getBoolean(KEY_HIDE_WIFI_DATA_ACTIVITY, false)
            report("v11 remote config: enabled=$enabled mobile=$mobile wifi=$wifi")
            if (!enabled) return
            // Independent setup: a legacy signal failure must not prevent arrow hooks.
            if (mobile || wifi) runCatching {
                TrafficArrowHooks(this).install(param.defaultClassLoader, mobile, wifi)
            }.onFailure { report("Traffic arrow setup failed", it) }
            val typeMode = prefs.getInt(KEY_MOBILE_NETWORK_TYPE_MODE, 0)
            val hideMode = prefs.getInt(KEY_MOBILE_SIGNAL_HIDE_MODE, 0)
            if (typeMode != 0 || hideMode != 0) {
                val hooks = SignalHooks(this)
                if (typeMode == 1 || hideMode == 1) runCatching { hooks.installMobileSignalHook(param.defaultClassLoader, prefs) }
                    .onFailure { report("Mobile signal setup failed", it) }
                runCatching { hooks.installVisibility(prefs) }
                    .onFailure { report("Mobile signal visibility setup failed", it) }
            }
        }.onFailure { report("Signal setup failed", it) }
    }

    private fun report(message: String, error: Throwable? = null) {
        if (error == null) {
            Log.i("HyperBGSignal", message)
            runCatching { log(Log.INFO, "HyperBGSignal", message) }
        } else {
            Log.w("HyperBGSignal", message, error)
            runCatching { log(Log.WARN, "HyperBGSignal", message, error) }
        }
    }
}
