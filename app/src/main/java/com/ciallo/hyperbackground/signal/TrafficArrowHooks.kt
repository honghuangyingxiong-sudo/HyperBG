package com.ciallo.hyperbackground.signal

import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.util.Log
import android.widget.ImageView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Modifier
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Arrow-only hooks; no timers, layout scans, or global visibility replacement. */
internal class TrafficArrowHooks(private val module: XposedModule) {
    private val tag = "HyperBGSignal"
    private val seen = ConcurrentHashMap.newKeySet<String>()
    // Bound cache: never retain views or contexts across SystemUI rebinds.
    private val names = ConcurrentHashMap<Int, String>()
    private val sharedModelHit = AtomicBoolean(false)
    private val mobileFlowHit = AtomicBoolean(false)

    fun install(loader: ClassLoader, mobile: Boolean, wifi: Boolean) {
        report("v11 traffic install: mobile=$mobile wifi=$wifi")
        if (mobile) attempt("mobile upstream visibility") { installMobileFlow(loader) }
        // AOSP uses this model for both radios. Never modify it for a single-radio selection.
        if (mobile && wifi) attempt("shared activity model") { installSharedModel(loader) }
        attempt("arrow resource binding") { installResourceHook(mobile, wifi) }
        if (wifi) attempt("Wi-Fi drawable binding") { installWifiDrawableHook() }
    }

    private fun installSharedModel(loader: ClassLoader) {
        val type = Class.forName("com.android.systemui.statusbar.pipeline.shared.data.model.DataActivityModel", false, loader)
        val primitive = Boolean::class.javaPrimitiveType!!
        val ctor = type.getDeclaredConstructor(primitive, primitive).apply { isAccessible = true }
        module.hook(ctor).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperbg:traffic-shared-model").intercept { chain ->
                if (sharedModelHit.compareAndSet(false, true)) report("shared activity model matched")
                chain.proceed(arrayOf(false, false))
            }
        report("shared activity model installed")
    }

    private fun installMobileFlow(loader: ClassLoader) {
        val type = Class.forName("com.android.systemui.statusbar.pipeline.mobile.ui.viewmodel.MiuiCellularIconVM", false, loader)
        val method = type.getDeclaredMethod("getInOutVisible").apply { isAccessible = true }
        val returnType = method.returnType
        if (returnType.name != "kotlinx.coroutines.flow.Flow") {
            report("mobile visibility skipped: unexpected ${returnType.name}")
            return
        }
        // Use SystemUI's own coroutine Flow factory rather than a proxy implementing collect.
        // If the factory is absent/obfuscated, the independent resource hook remains available.
        // Derive the facade name from SystemUI at runtime. R8 rewrites a literal
        // Class.forName target to our module's obfuscated FlowKt class.
        val factory = loader.loadClass(returnType.name + "Kt")
            .methods.firstOrNull { it.name == "flowOf" && Modifier.isStatic(it.modifiers) &&
                it.parameterCount == 1 && it.parameterTypes[0] == Any::class.java &&
                returnType.isAssignableFrom(it.returnType) }
            ?: error("flowOf(T) not available")
        val hidden = factory.invoke(null, false) ?: error("flowOf returned null")
        require(returnType.isInstance(hidden))
        module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperbg:traffic-mobile-flow").intercept { chain ->
                chain.proceed()
                if (mobileFlowHit.compareAndSet(false, true)) report("mobile visibility flow matched")
                hidden
            }
        report("mobile visibility flow installed")
    }

    private fun installResourceHook(mobile: Boolean, wifi: Boolean) {
        val method = ImageView::class.java.getMethod("setImageResource", Int::class.javaPrimitiveType!!)
        module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperbg:traffic-resource").intercept { chain ->
                val view = chain.thisObject as? ImageView ?: return@intercept chain.proceed()
                val resId = chain.getArg(0) as? Int ?: return@intercept chain.proceed()
                if (resId == 0) return@intercept chain.proceed()
                val resource = if (mobile) name(view.resources, resId) else ""
                val mobileMatch = mobile && (resource.startsWith("com.android.systemui:drawable/stat_sys_signal_data_left") ||
                    resource.startsWith("com.android.systemui:drawable/stat_sys_signal_inout_left"))
                val wifiMatch = wifi && isWifiActivityView(view)
                if (mobileMatch || wifiMatch) {
                    hit(if (mobileMatch) "mobile resource" else "wifi resource", resource)
                    chain.proceed(arrayOf(0))
                } else chain.proceed()
            }
        report("arrow resource hook installed")
    }

    private fun installWifiDrawableHook() {
        val method = ImageView::class.java.getMethod("setImageDrawable", Drawable::class.java)
        module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("hyperbg:traffic-wifi-drawable").intercept { chain ->
                val view = chain.thisObject as? ImageView ?: return@intercept chain.proceed()
                if (chain.getArg(0) != null && isWifiActivityView(view)) {
                    hit("wifi drawable", "wifi_activity")
                    chain.proceed(arrayOf<Any?>(null))
                } else chain.proceed()
            }
        report("Wi-Fi drawable hook installed")
    }

    private fun isWifiActivityView(view: ImageView): Boolean =
        name(view.resources, view.id) == "com.android.systemui:id/wifi_activity"

    private fun name(resources: Resources, id: Int): String {
        if (id <= 0) return ""
        names[id]?.let { return it }
        val result = runCatching { resources.getResourceName(id).lowercase(Locale.ROOT) }.getOrDefault("")
        // Cache only resolved SystemUI names. Do not assume that missing IDs stay missing.
        if (result.startsWith("com.android.systemui:") && names.size < 512) names.putIfAbsent(id, result)
        return result
    }

    private fun hit(kind: String, resource: String) {
        if (seen.size < 24 && seen.add("$kind:$resource")) report("blocked $kind: $resource")
    }

    private inline fun attempt(label: String, block: () -> Unit) {
        runCatching(block).onFailure { report("$label unavailable", it) }
    }

    private fun report(message: String, error: Throwable? = null) {
        if (error == null) {
            Log.i(tag, message)
            runCatching { module.log(Log.INFO, tag, message) }
        } else {
            Log.w(tag, message, error)
            runCatching { module.log(Log.WARN, tag, message, error) }
        }
    }
}
