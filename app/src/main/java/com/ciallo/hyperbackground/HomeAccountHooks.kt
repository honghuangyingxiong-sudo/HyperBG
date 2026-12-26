package com.ciallo.hyperbackground

import android.os.Looper
import android.os.Trace
import android.widget.ImageView
import android.widget.TextView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule

internal object HomeAccountHooks {
    private const val HOST = "com.android.settings.MiuiSettings"
    private const val ACCOUNT = "com.android.settings.accounts.XiaomiAccountInfoController"

    // Hook only the typed overload. A bridge call would otherwise enter twice.
    // Install the adapter boundary last so partial installation cannot defer work.
    fun install(module: XposedModule, loader: ClassLoader) {
        runCatching {
            val owner = loader.loadClass(ACCOUNT)
            val adapter = loader.loadClass("$HOST\$HeaderAdapter")
            val holder = loader.loadClass("$HOST\$HeaderViewHolder")
            val text = TextView::class.java
            val bind = adapter.getDeclaredMethod("onBindViewHolder", holder, Int::class.javaPrimitiveType!!)
            val status = owner.getDeclaredMethod("setStatusView", text)
            val update = owner.getDeclaredMethod("updateStatus").apply { isAccessible = true }
            val setup = owner.getDeclaredMethod("setUpTextView", ImageView::class.java, text, text, text)
            if (listOf(bind, status, update, setup).any {
                    it.returnType != Void.TYPE || java.lang.reflect.Modifier.isStatic(it.modifiers)
                }) return

            val binding = HomeBind()
            var logged = false
            val main = Looper.getMainLooper()
            module.hook(update).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("settings:home-account-update").intercept { chain ->
                    val target = chain.thisObject
                    if (Looper.myLooper() !== main || target == null) return@intercept chain.proceed()
                    if (binding.defer(target)) {
                        if (!logged) {
                            logged = true
                            HookRuntime.log("[HyperBackground] Settings home: coalesced account row bind")
                        }
                        return@intercept null
                    }
                    if (!Trace.isEnabled()) return@intercept chain.proceed()
                    Trace.beginSection(if (binding.active) "HBG.rowBind" else "HBG.rowRefresh")
                    try { chain.proceed() } finally { Trace.endSection() }
                }
            module.hook(status).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("settings:home-account-status").intercept { chain ->
                    if (Looper.myLooper() !== main || !binding.active) return@intercept chain.proceed()
                    val target = chain.thisObject ?: return@intercept chain.proceed()
                    val view = chain.getArg(0) as? TextView ?: return@intercept chain.proceed()
                    if (!BackgroundApplier.isSettingsHomeHost(view.context) ||
                        !BackgroundApplier.isSecondaryReadabilityContext(view.context) ||
                        !BackgroundApplier.settingsMenuGlassEnabled()
                    ) return@intercept chain.proceed()
                    binding.enterStatus(target)
                    try { chain.proceed() } finally { binding.leaveStatus() }
                }
            module.hook(bind).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("settings:home-account-bind").intercept { chain ->
                    if (Looper.myLooper() !== main) return@intercept chain.proceed()
                    binding.begin()
                    try { chain.proceed() } finally {
                        // Older/different adapters may omit setUpTextView. Flush synchronously
                        // before returning the row to RecyclerView, even on an early exit.
                        binding.finish()?.let { controller ->
                            runCatching { update.invoke(controller) }.onFailure {
                                HookRuntime.log("[HyperBackground] Settings home: account bind fallback failed")
                            }
                        }
                    }
                }
            installTitle(module, owner)
            AccountRowHooks.install(module, owner, loader, binding)
        }.onFailure {
            HookRuntime.log("[HyperBackground] Settings home: using native account bind")
        }
    }

    // No global TextView hook. Never retain the label, suppress spans, touch a
    // blank/login state or interfere with system summary and security updates.
    private fun installTitle(module: XposedModule, owner: Class<*>) {
        runCatching {
            val title = owner.getDeclaredField("mTitle").apply { isAccessible = true }
            val setter = owner.getDeclaredMethod("setTitle", String::class.java)
            if (title.type != TextView::class.java || setter.returnType != Void.TYPE) return
            var logged = false
            module.hook(setter).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("settings:home-account-label").intercept { chain ->
                    val value = chain.getArg(0) as? String
                    if (value.isNullOrEmpty() || Looper.myLooper() !== Looper.getMainLooper())
                        return@intercept chain.proceed()
                    val label = title.get(chain.thisObject) as? TextView ?: return@intercept chain.proceed()
                    if (label.javaClass == TextView::class.java && label.id == android.R.id.title &&
                        label.isAttachedToWindow && label.layout != null && value.equals(label.text as? String) &&
                        label.transformationMethod == null && label.filters.isEmpty() &&
                        BackgroundApplier.isSettingsHomeHost(label.context) &&
                        BackgroundApplier.isSecondaryReadabilityContext(label.context) &&
                        BackgroundApplier.settingsMenuGlassEnabled()
                    ) {
                        if (!logged) {
                            logged = true
                            HookRuntime.log("[HyperBackground] Settings home: retained unchanged plain title")
                        }
                        return@intercept null
                    }
                    chain.proceed()
                }
        }
    }
}
