package com.ciallo.hyperbackground.dynamic.search

import android.app.Activity
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PorterDuff
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.ciallo.hyperbackground.BackgroundApplier
import com.ciallo.hyperbackground.BackgroundContract
import com.ciallo.hyperbackground.HookRuntime
import com.ciallo.hyperbackground.appearance.CARD_BACKGROUND_SOFT_GLASS
import com.ciallo.hyperbackground.appearance.CARD_BACKGROUND_COLOR
import com.ciallo.hyperbackground.appearance.CARD_BACKGROUND_FROST
import com.ciallo.hyperbackground.appearance.ComponentKeys
import com.ciallo.hyperbackground.appearance.KEY_APP_COMPONENT_DISABLED
import com.ciallo.hyperbackground.appearance.KEY_APP_SCOPE_DISABLED
import com.ciallo.hyperbackground.appearance.KEY_CARD_BACKGROUND_MODE
import com.ciallo.hyperbackground.appearance.KEY_CARD_DARK_FOLLOWS_LIGHT
import com.ciallo.hyperbackground.appearance.KEY_COMPONENT_SEARCH
import com.ciallo.hyperbackground.appearance.KEY_CUSTOM_CARD_ENABLED
import com.ciallo.hyperbackground.appearance.KEY_DARK_FROST_COLOR
import com.ciallo.hyperbackground.appearance.KEY_DARK_CARD_BLUR
import com.ciallo.hyperbackground.appearance.KEY_DARK_CARD_COLOR
import com.ciallo.hyperbackground.appearance.KEY_DARK_SOFT_GLASS
import com.ciallo.hyperbackground.appearance.KEY_LIGHT_FROST_COLOR
import com.ciallo.hyperbackground.appearance.KEY_LIGHT_CARD_BLUR
import com.ciallo.hyperbackground.appearance.KEY_LIGHT_CARD_COLOR
import com.ciallo.hyperbackground.dynamic.material.DynamicFrostDrawable
import com.ciallo.hyperbackground.appearance.KEY_LIGHT_SOFT_GLASS
import com.ciallo.hyperbackground.appearance.KEY_SETTINGS_MENU_GLASS_ENABLED
import com.ciallo.hyperbackground.dynamic.material.DynamicMaterialPalette
import com.ciallo.hyperbackground.dynamic.material.DynamicSoftGlassDrawable
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/** Own MIUIX search surfaces independently of rounded standalone cards. */
internal object DynamicSearchMaterialHook {
    private const val TAG = "HyperBackgroundSearch"
    private const val STUB = "miuix.appcompat.app.SearchModeStubView"
    private const val ACTION = "miuix.appcompat.internal.app.widget.SearchActionModeView"
    private const val MATERIAL = "miuix.appcompat.app.SearchViewMaterialImpl"

    private data class Surface(val original: Drawable, var replacement: Drawable? = null, var mode: Int = -1)
    private val tracked = Collections.synchronizedMap(WeakHashMap<View, Surface>())
    private val owners = Collections.synchronizedMap(WeakHashMap<View, Unit>())
    private val nativeMaterials = Collections.synchronizedMap(WeakHashMap<View, Pair<WeakReference<Any>, WeakReference<View>>>())
    private val restoringNative = ThreadLocal<Boolean>()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var palette = DynamicMaterialPalette()
    private var preferences: SharedPreferences? = null
    private val keys = setOf(
        KEY_CUSTOM_CARD_ENABLED, KEY_CARD_BACKGROUND_MODE, KEY_COMPONENT_SEARCH,
        KEY_CARD_DARK_FOLLOWS_LIGHT, KEY_LIGHT_FROST_COLOR, KEY_DARK_FROST_COLOR,
        KEY_LIGHT_CARD_COLOR, KEY_DARK_CARD_COLOR, KEY_LIGHT_CARD_BLUR, KEY_DARK_CARD_BLUR,
        KEY_LIGHT_SOFT_GLASS, KEY_DARK_SOFT_GLASS,
        KEY_SETTINGS_MENU_GLASS_ENABLED,
        KEY_APP_SCOPE_DISABLED, KEY_APP_COMPONENT_DISABLED,
    )
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == null || key in keys) {
            palette = DynamicMaterialPalette.read(prefs)
            handler.post {
                synchronized(owners) { owners.keys.toList() }.forEach { owner ->
                    if (owner.isAttachedToWindow) applyChildren(owner)
                }
            }
        }
    }

    private class Owner(val type: Class<*>, val parent: java.lang.reflect.Method)
    private var ownerTypes = emptyList<Owner>()

    fun install(module: XposedModule, loader: ClassLoader, prefs: SharedPreferences) {
        // TeleService only contains the action-mode owner. Resolve the two independently.
        val types = listOf(STUB, ACTION).mapNotNull { name ->
            runCatching {
                val type = Class.forName(name, false, loader)
                val parent = type.getMethod("getMaterialTargetParent")
                if (!ViewGroup::class.java.isAssignableFrom(parent.returnType)) return@runCatching null
                Owner(type, parent.apply { isAccessible = true })
            }.getOrNull()
        }
        if (types.isEmpty()) return
        ownerTypes = types
        preferences?.unregisterOnSharedPreferenceChangeListener(listener)
        preferences = prefs
        palette = DynamicMaterialPalette.read(prefs)
        prefs.registerOnSharedPreferenceChangeListener(listener)

        // Register only the two MIUIX constructors, not the framework attach path of every ViewGroup.
        for ((index, owner) in types.withIndex()) {
            owner.type.declaredConstructors.forEachIndexed { ctorIndex, ctor ->
                module.hook(ctor).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("dynamic-search:owner-$index-$ctorIndex").intercept { chain ->
                        val result = chain.proceed()
                        (chain.thisObject as? ViewGroup)?.let { watch(it) }
                        result
                    }
            }
        }

        val material = runCatching { Class.forName(MATERIAL, false, loader) }.getOrNull()
        val methods = material?.let { SearchMaterialMethods.resolve(it, View::class.java, HookRuntime.targetPackage) }
        if (methods == null) {
            module.log(android.util.Log.INFO, TAG, "Installed search owner fallback")
            return
        }
        // MIUIX replaces the shader on floating/collapsed transitions. Only listen to its setters.
        module.hook(methods.apply).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("dynamic-search:native-material").intercept { chain ->
                val result = chain.proceed()
                if (restoringNative.get() == true) return@intercept result
                val view = chain.getArg(0) as? View ?: return@intercept result
                val owner = findOwner(view) ?: return@intercept result
                watch(owner)
                val instance = chain.thisObject ?: return@intercept result
                for (surface in ownedChildren(owner)) {
                    nativeMaterials[surface] = WeakReference(instance) to WeakReference(view)
                    apply(surface)
                }
                result
            }
        module.hook(methods.clear).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("dynamic-search:native-clear").intercept { chain ->
                val owner = (chain.getArg(0) as? View)?.let { findOwner(it) }
                if (owner != null) ownedChildren(owner).forEach {
                    nativeMaterials.remove(it)
                    restore(it, false)
                }
                chain.proceed()
            }
        reapplyNative = refresh@{ surface ->
            val (materialRef, targetRef) = nativeMaterials[surface] ?: return@refresh
            val instance = materialRef.get() ?: return@refresh
            val target = targetRef.get() ?: return@refresh
            if (methods.enabled.invoke(instance) == true) {
                restoringNative.set(true)
                try {
                    methods.apply.invoke(instance, target)
                } finally {
                    restoringNative.remove()
                }
            }
        }
        module.log(android.util.Log.INFO, TAG, if (methods.compact || types.size == 1)
            "Installed search material compatibility" else "Installed search material native")
    }

    private fun applyChildren(owner: View) {
        ownedChildren(owner).forEach(::apply)
    }

    private var reapplyNative: ((View) -> Unit)? = null

    private fun watch(owner: View) {
        if (owners.put(owner, Unit) != null) return
        owner.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
            private var observer: ViewTreeObserver? = null
            override fun onViewAttachedToWindow(v: View) {
                if (!palette.enabledFor(HookRuntime.targetPackage, ComponentKeys.SEARCH)) return
                observer = v.viewTreeObserver.takeIf { it.isAlive }?.also { it.addOnPreDrawListener(this) }
            }
            private fun cancel() {
                observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
                observer = null
            }
            override fun onPreDraw(): Boolean {
                cancel()
                if (owner.isAttachedToWindow) applyChildren(owner)
                return true
            }
            override fun onViewDetachedFromWindow(v: View) {
                cancel()
                ownedChildren(v).forEach { child ->
                    nativeMaterials.remove(child)
                    restore(child, false)
                }
            }
        })
    }

    private fun ownedChildren(owner: View): List<View> {
        owner as? ViewGroup ?: return emptyList()
        // Both SearchModeStubView and SearchActionModeView expose their material parent as a
        // direct child. The painted surface can be that child or one level below it.
        val getter = ownerTypes.firstOrNull { it.type.isInstance(owner) }?.parent ?: return emptyList()
        val parent = runCatching { getter.invoke(owner) as? ViewGroup }.getOrNull() ?: return emptyList()
        val result = ArrayList<View>(1)
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (isSearchSurface(child)) result.add(child)
        }
        if (result.isEmpty() && isSearchSurface(parent)) result.add(parent)
        return result
    }

    private fun isSearchSurface(view: View): Boolean {
        if (view !is ViewGroup || view.background == null) return false
        if (view.findViewById<View>(android.R.id.input) != null) return true
        val resourceName = runCatching {
            if (view.id == View.NO_ID || view.id == 0) ""
            else view.resources.getResourceEntryName(view.id).lowercase()
        }.getOrDefault("")
        return resourceName.contains("search") || resourceName.contains("inputarea")
    }

    private fun findOwner(view: View): View? {
        var current: View? = view
        repeat(4) {
            val candidate = current ?: return null
            if (ownerTypes.any { it.type.isInstance(candidate) }) return candidate
            current = candidate.parent as? View
        }
        return null
    }

    private fun apply(view: View) {
        val config = palette
        if (!config.enabledFor(HookRuntime.targetPackage, ComponentKeys.SEARCH)) {
            restore(view)
            return
        }
        if (!view.isAttachedToWindow) return
        val night = view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val dark = night && !config.darkFollowsLight
        val current = view.background ?: return
        // Settings' search bar is part of the wallpaper readability surface. Its global
        // card mode may remain solid-color, so force the same soft-glass treatment used by
        // secondary Settings cards without changing search surfaces in other apps.
        val settingsSearch = isSettingsSearchSurface(view) &&
            BackgroundApplier.settingsMenuGlassEnabledFor(BackgroundContract.PACKAGE_SETTINGS)
        val mode = if (settingsSearch) CARD_BACKGROUND_SOFT_GLASS else config.mode
        val previous = tracked[view]
        val state = if (previous == null || current !== previous.replacement && current !== previous.original) {
            if (previous != null) clearEffects(view, previous.mode)
            Surface(current).also { tracked[view] = it }
        } else previous
        if (state.mode != mode) {
            clearEffects(view, state.mode)
            if (state.mode == CARD_BACKGROUND_SOFT_GLASS) state.original.setTintList(null)
        }
        val color = if (settingsSearch) {
            if (dark) android.graphics.Color.argb(0xC4, 28, 29, 33)
            else android.graphics.Color.argb(0x98, 184, 188, 194)
        } else if (dark) config.darkFrost else config.lightFrost
        val density = view.resources.displayMetrics.density
        when (mode) {
            CARD_BACKGROUND_SOFT_GLASS -> {
                if (view.background === state.replacement) view.background = state.original
                state.replacement = null
                if (view.isHardwareAccelerated && DynamicSoftGlassDrawable.applyToView(
                        view, color, if (dark) config.darkGlass else config.lightGlass, density,
                    )
                ) state.mode = mode else {
                    DynamicSoftGlassDrawable.clearFromView(view)
                    state.mode = -1
                }
            }
            CARD_BACKGROUND_FROST, CARD_BACKGROUND_COLOR -> {
                val fill = if (mode == CARD_BACKGROUND_COLOR) {
                    if (dark) config.dark else config.light
                } else color
                val replacement = tintedBackground(state.original, view, fill)
                view.background = replacement
                state.replacement = replacement
                state.mode = mode
                if (mode == CARD_BACKGROUND_FROST &&
                    (!view.isHardwareAccelerated || !DynamicFrostDrawable.applyToView(
                        view, if (dark) config.darkBlur else config.lightBlur, density,
                    ))
                ) DynamicFrostDrawable.clearFromView(view)
            }
        }
    }

    private fun isSettingsSearchSurface(view: View): Boolean {
        var node: View? = view
        repeat(8) {
            val current = node ?: return@repeat
            val name = runCatching {
                if (current.id == View.NO_ID || current.id == 0) ""
                else current.resources.getResourceEntryName(current.id).lowercase()
            }.getOrDefault("")
            if (name == "search_mode_stub" || name == "search_container" ||
                name == "search_panel" || name == "search_view" || name == "search_bar" ||
                name.contains("search_src_text") || name.contains("search_edit_text") ||
                name.contains("miuix_appcompat_search") || name.contains("inputarea") ||
                current.javaClass.name.contains(STUB) || current.javaClass.name.contains(ACTION)
            ) return true
            node = current.parent as? View
        }
        var context = view.context
        repeat(8) {
            when (context) {
                is Activity -> return context.packageName == BackgroundContract.PACKAGE_SETTINGS
                is ContextWrapper -> {
                    if (context.baseContext === context) return false
                    context = context.baseContext
                }
                else -> return false
            }
        }
        return false
    }

    private fun tintedBackground(original: Drawable, view: View, color: Int): Drawable {
        val copy = runCatching {
            original.constantState?.newDrawable(view.resources, view.context.theme)?.mutate()
        }.getOrNull() ?: return ColorDrawable(color)
        val childSet = runCatching {
            if (copy.javaClass.name != "miuix.smooth.SmoothContainerDrawable2") return@runCatching false
            copy.javaClass.getMethod("setChildDrawable", Drawable::class.java)
                .invoke(copy, ColorDrawable(color))
            true
        }.getOrDefault(false)
        if (!childSet) copy.setColorFilter(color, PorterDuff.Mode.SRC_IN)
        return copy
    }

    private fun clearEffects(view: View, mode: Int) {
        when (mode) {
            CARD_BACKGROUND_SOFT_GLASS -> DynamicSoftGlassDrawable.clearFromView(view)
            CARD_BACKGROUND_FROST -> DynamicFrostDrawable.clearFromView(view)
        }
    }

    private fun restore(view: View, restoreNative: Boolean = true) {
        val state = tracked.remove(view) ?: return
        clearEffects(view, state.mode)
        if (view.background === state.replacement) view.background = state.original
        if (state.mode == CARD_BACKGROUND_SOFT_GLASS) state.original.setTintList(null)
        if (restoreNative && view.isAttachedToWindow) {
            runCatching { reapplyNative?.invoke(view) }
        }
    }
}
