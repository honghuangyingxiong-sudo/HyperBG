package com.ciallo.hyperbackground.dynamic.bar

import android.content.SharedPreferences
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewOutlineProvider
import com.ciallo.hyperbackground.BackgroundContract
import com.ciallo.hyperbackground.appearance.ComponentKeys
import com.ciallo.hyperbackground.appearance.KEY_APP_COMPONENT_DISABLED
import com.ciallo.hyperbackground.appearance.KEY_APP_SCOPE_DISABLED
import com.ciallo.hyperbackground.appearance.KEY_CARD_BACKGROUND_MODE
import com.ciallo.hyperbackground.appearance.KEY_CARD_DARK_FOLLOWS_LIGHT
import com.ciallo.hyperbackground.appearance.KEY_COMPONENT_FLOATING_BAR
import com.ciallo.hyperbackground.appearance.KEY_CUSTOM_CARD_ENABLED
import com.ciallo.hyperbackground.appearance.KEY_DARK_CARD_BLUR
import com.ciallo.hyperbackground.appearance.KEY_DARK_CARD_COLOR
import com.ciallo.hyperbackground.appearance.KEY_DARK_FROST_COLOR
import com.ciallo.hyperbackground.appearance.KEY_DARK_SOFT_GLASS
import com.ciallo.hyperbackground.appearance.KEY_LIGHT_CARD_BLUR
import com.ciallo.hyperbackground.appearance.KEY_LIGHT_CARD_COLOR
import com.ciallo.hyperbackground.appearance.KEY_LIGHT_FROST_COLOR
import com.ciallo.hyperbackground.appearance.CARD_BACKGROUND_COLOR
import com.ciallo.hyperbackground.appearance.KEY_LIGHT_SOFT_GLASS
import com.ciallo.hyperbackground.appearance.KEY_SETTINGS_MENU_GLASS_ENABLED
import com.ciallo.hyperbackground.HookRuntime
import com.ciallo.hyperbackground.dynamic.material.DynamicMaterialPalette
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap

/** Only suspended MIUIX action menus; docked bottom bars keep their native material. */
internal object DynamicFloatingBarHook {
    private const val TAG = "HyperBackgroundBars"
    private const val VIEW_CLASS = "miuix.appcompat.internal.view.menu.action.ResponsiveActionMenuView"

    // MIUIX refreshes its background on setSuspendEnabled and setEnableBlur.
    // Remember whether the layout pass needs our material until that state changes.
    private enum class BarState { DOCKED, FLOATING, MATERIAL }
    private val views = Collections.synchronizedMap(WeakHashMap<View, BarState>())
    private val materialSignatures = Collections.synchronizedMap(WeakHashMap<View, Int>())
    private val handler = Handler(Looper.getMainLooper())
    private var preferences: SharedPreferences? = null
    @Volatile private var palette = DynamicMaterialPalette()
    private var refresh: (() -> Unit)? = null
    private val keys = setOf(
        KEY_CUSTOM_CARD_ENABLED, KEY_COMPONENT_FLOATING_BAR, KEY_CARD_BACKGROUND_MODE,
        KEY_CARD_DARK_FOLLOWS_LIGHT, KEY_LIGHT_CARD_COLOR, KEY_DARK_CARD_COLOR,
        KEY_LIGHT_FROST_COLOR, KEY_DARK_FROST_COLOR, KEY_LIGHT_CARD_BLUR, KEY_DARK_CARD_BLUR,
        KEY_LIGHT_SOFT_GLASS, KEY_DARK_SOFT_GLASS,
        KEY_SETTINGS_MENU_GLASS_ENABLED,
        KEY_APP_SCOPE_DISABLED, KEY_APP_COMPONENT_DISABLED,
    )
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == null || key in keys) {
            palette = DynamicMaterialPalette.read(prefs)
            handler.post { refresh?.invoke() }
        }
    }

    fun install(module: XposedModule, loader: ClassLoader, prefs: SharedPreferences) {
        val type = Class.forName(VIEW_CLASS, false, loader)
        val namedUpdate = runCatching { type.getDeclaredMethod("updateBackground") }.getOrNull()
        val compact = namedUpdate == null
        val search = compact && HookRuntime.targetPackage == "com.android.quicksearchbox"
        val mms = compact && HookRuntime.targetPackage == BackgroundContract.PACKAGE_MMS
        if (mms) {
            // In the SMS build setSuspendEnabled writes f and the blur callback
            // writes G. Both call A(), which chooses u only for a floating menu.
            check(type.superclass?.name == "miuix.appcompat.internal.view.menu.action.b" &&
                type.getDeclaredField("v").type.name == "miuix.view.m" &&
                type.getDeclaredField("Q").type.name == VIEW_CLASS + "\$a" &&
                type.getDeclaredField("s").type == Drawable::class.java &&
                type.getDeclaredField("t").type == android.graphics.drawable.ColorDrawable::class.java &&
                type.getDeclaredMethod("setSuspendEnabled", Boolean::class.javaPrimitiveType).returnType == Void.TYPE)
        } else if (search) {
            // Search's MIUIX has inlined both getters. setSuspendEnabled writes e
            // and the native blur callback writes Q immediately before r().
            check(type.superclass?.name == "miuix.appcompat.internal.view.menu.action.i" &&
                type.getDeclaredField("F").type.name == "miuix.view.h" &&
                type.getDeclaredField("T").type.name == "miuix.appcompat.internal.view.menu.action.r" &&
                type.getDeclaredField("C").type == Drawable::class.java &&
                type.getDeclaredField("D").type == android.graphics.drawable.ColorDrawable::class.java &&
                type.getDeclaredMethod("setSuspendEnabled", Boolean::class.javaPrimitiveType).returnType == Void.TYPE)
        } else if (compact) {
            // Both OS4 hosts rename these methods. Check the companion fields and
            // blur helper as well as the method signatures before using short names.
            val helper = when (HookRuntime.targetPackage) {
                BackgroundContract.PACKAGE_MILINK -> "miuix.view.r"
                BackgroundContract.PACKAGE_BUGREPORT -> "miuix.view.MiuiMaterialUiHelper"
                else -> throw NoSuchMethodException("ResponsiveActionMenuView.updateBackground")
            }
            check(type.getDeclaredField("g").type == Boolean::class.javaPrimitiveType &&
                type.getDeclaredField("x").type.name == helper &&
                type.getDeclaredField("R").type == ViewOutlineProvider::class.java &&
                type.getDeclaredMethod("setSuspendEnabled", Boolean::class.javaPrimitiveType).returnType == Void.TYPE)
        }
        val update = namedUpdate ?: type.getDeclaredMethod(when {
            mms -> "A"
            search -> "r"
            else -> "c0"
        })
        val source = type.getDeclaredField(when {
            mms -> "u"
            search -> "E"
            compact -> "w"
            else -> "mSuspendMenuBackground"
        })
        val suspended: (View) -> Boolean
        val blurred: (View) -> Boolean
        if (search || mms) {
            val floatingFlag = type.getDeclaredField(if (mms) "f" else "e")
            val blurFlag = type.getDeclaredField(if (mms) "G" else "Q")
            check(Modifier.isPublic(update.modifiers) && Modifier.isFinal(update.modifiers) &&
                !Modifier.isStatic(update.modifiers) && update.returnType == Void.TYPE &&
                source.type == Drawable::class.java && !Modifier.isStatic(source.modifiers) &&
                floatingFlag.type == Boolean::class.javaPrimitiveType && !Modifier.isStatic(floatingFlag.modifiers) &&
                blurFlag.type == Boolean::class.javaPrimitiveType && !Modifier.isStatic(blurFlag.modifiers))
            floatingFlag.isAccessible = true
            blurFlag.isAccessible = true
            suspended = { floatingFlag.getBoolean(it) }
            blurred = { blurFlag.getBoolean(it) }
        } else {
            val suspend = if (compact) type.getDeclaredMethod("S") else type.getMethod("isSuspend")
            val blur = if (compact) type.getDeclaredMethod("M") else type.getMethod("isApplyBlur")
            if (compact) {
                check(Modifier.isPrivate(update.modifiers) && !Modifier.isStatic(update.modifiers) &&
                    update.returnType == Void.TYPE && source.type == Drawable::class.java &&
                    Modifier.isPrivate(source.modifiers) && !Modifier.isStatic(source.modifiers) &&
                    Modifier.isPublic(suspend.modifiers) && !Modifier.isStatic(suspend.modifiers) &&
                    suspend.returnType == Boolean::class.javaPrimitiveType &&
                    Modifier.isPublic(blur.modifiers) && !Modifier.isStatic(blur.modifiers) &&
                    blur.returnType == Boolean::class.javaPrimitiveType)
            }
            suspended = { suspend.invoke(it) == true }
            blurred = { blur.invoke(it) == true }
        }
        update.isAccessible = true
        source.isAccessible = true
        val layout = type.getDeclaredMethod(
            "onLayout", Boolean::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val detach = type.getDeclaredMethod("onDetachedFromWindow").apply { isAccessible = true }

        fun updateState(view: View): BarState {
            val config = palette
            val floating = suspended(view)
            val active = floating && config.enabledFor(HookRuntime.targetPackage, ComponentKeys.FLOATING_BAR)
            val nativeBlur = active && blurred(view)
            val state = when {
                !floating -> BarState.DOCKED
                active && !nativeBlur && config.mode != CARD_BACKGROUND_COLOR -> BarState.MATERIAL
                else -> BarState.FLOATING
            }
            views[view] = state
            if (state != BarState.MATERIAL && materialSignatures.remove(view) != null) FloatingBarMaterial.clear(view)
            // Only an explicitly selected solid fill may replace native blur.
            if (active && (!nativeBlur || config.mode == CARD_BACKGROUND_COLOR)) {
                val original = source.get(view) as? Drawable
                FloatingBarMaterial.background(original, view.context, config)?.let { view.background = it }
            }
            return state
        }

        module.hook(update).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("dynamic-bars:suspended-background").intercept { chain ->
                val result = chain.proceed()
                (chain.thisObject as? View)?.let { updateState(it) }
                result
            }

        module.hook(layout).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("dynamic-bars:material-layout").intercept { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? View ?: return@intercept result
                if (!view.isAttachedToWindow || (views[view] ?: updateState(view)) != BarState.MATERIAL) {
                    return@intercept result
                }
                val signature = FloatingBarMaterial.signature(view, palette)
                val previous = materialSignatures[view]
                if (previous != null && previous != signature) {
                    FloatingBarMaterial.clear(view)
                    materialSignatures.remove(view)
                }
                if (signature != 0 && materialSignatures[view] != signature &&
                    FloatingBarMaterial.apply(view, palette)
                ) materialSignatures[view] = signature
                result
            }

        module.hook(detach).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("dynamic-bars:material-detach").intercept { chain ->
                val view = chain.thisObject as? View
                if (view != null) views.remove(view)
                if (view != null && materialSignatures.remove(view) != null) {
                    FloatingBarMaterial.clear(view)
                }
                chain.proceed()
            }

        preferences?.unregisterOnSharedPreferenceChangeListener(listener)
        preferences = prefs
        palette = DynamicMaterialPalette.read(prefs)
        refresh = {
            val active = synchronized(views) {
                views.entries.mapNotNull { (view, state) -> view.takeIf { state != BarState.DOCKED } }
            }
            active.forEach { view ->
                if (view.isAttachedToWindow) runCatching {
                    update.invoke(view)
                    view.requestLayout()
                }
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        if (compact) module.log(Log.INFO, TAG, "Installed floating bar compatibility")
    }
}
