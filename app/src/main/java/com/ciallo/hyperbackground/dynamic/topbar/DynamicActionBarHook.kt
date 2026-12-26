package com.ciallo.hyperbackground.dynamic.topbar

import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import com.ciallo.hyperbackground.BackgroundApplier
import com.ciallo.hyperbackground.BackgroundContract
import com.ciallo.hyperbackground.HookRuntime
import com.ciallo.hyperbackground.appearance.ComponentKeys
import com.ciallo.hyperbackground.appearance.KEY_APP_COMPONENT_DISABLED
import com.ciallo.hyperbackground.appearance.KEY_APP_SCOPE_DISABLED
import com.ciallo.hyperbackground.appearance.SETTINGS_APPEARANCE_PREFERENCES
import com.ciallo.hyperbackground.appearance.CARD_BACKGROUND_FROST
import com.ciallo.hyperbackground.appearance.CARD_BACKGROUND_SOFT_GLASS
import com.ciallo.hyperbackground.appearance.KEY_CARD_BACKGROUND_MODE
import com.ciallo.hyperbackground.appearance.KEY_CARD_DARK_FOLLOWS_LIGHT
import com.ciallo.hyperbackground.appearance.KEY_COMPONENT_TOP_BAR_BUTTON
import com.ciallo.hyperbackground.appearance.KEY_CUSTOM_CARD_ENABLED
import com.ciallo.hyperbackground.appearance.KEY_DARK_CARD_BLUR
import com.ciallo.hyperbackground.appearance.KEY_DARK_CARD_COLOR
import com.ciallo.hyperbackground.appearance.KEY_DARK_FROST_COLOR
import com.ciallo.hyperbackground.appearance.KEY_DARK_SOFT_GLASS
import com.ciallo.hyperbackground.appearance.KEY_LIGHT_CARD_BLUR
import com.ciallo.hyperbackground.appearance.KEY_LIGHT_CARD_COLOR
import com.ciallo.hyperbackground.appearance.KEY_LIGHT_FROST_COLOR
import com.ciallo.hyperbackground.appearance.KEY_LIGHT_SOFT_GLASS
import com.ciallo.hyperbackground.appearance.KEY_SETTINGS_MENU_GLASS_ENABLED
import com.ciallo.hyperbackground.dynamic.material.DynamicFrostDrawable
import com.ciallo.hyperbackground.dynamic.material.DynamicMaterialPalette
import com.ciallo.hyperbackground.dynamic.material.DynamicSoftGlassDrawable
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import org.luckypray.dexkit.DexKitBridge
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.min

/** Only MIUIX ActionBarContainer. Use the complete named contract first, DexKit for obfuscated variants. */
internal object DynamicActionBarHook {
    private const val TAG = "HyperBackgroundTopBar"
    private const val BAR = "miuix.appcompat.internal.app.widget.ActionBarContainer"

    // 顶栏按钮「浮动态」控制位。MIUIX 里它是 ActionBarView.mFloatingMode 的公开写入口：
    // 1 = 按钮常显胶囊底（原厂只在列表下拉、遮罩出现时才置 1），-1 = 交还给原厂自动判定。
    // 该方法是 MIUIX 公开 API，短信 / 设置两个 APK 都保留了名字，不需要 dex 反混淆。
    private const val FLOATING_ON = 1
    private const val FLOATING_AUTO = -1

    private val owned = Collections.synchronizedMap(WeakHashMap<ViewGroup, State>())
    private data class State(val blur: java.lang.ref.WeakReference<View>, var original: Drawable? = null, var cleared: Boolean = false,
                             var lastRadius: Float = -1f, var lastHeight: Int = -1, var lastAlpha: Float = 0f)

    /** 每个 ActionBarContainer 的按钮浮动钉住状态；failed 后不再重试，避免每帧刷日志。 */
    private class FloatingPin { var applied: Boolean? = null; var failed = false }
    private val floatingPins = Collections.synchronizedMap(WeakHashMap<ViewGroup, FloatingPin>())
    private data class ButtonSurface(
        val original: Drawable, val replacement: Drawable, val signature: Int,
        var materialApplied: Boolean = false,
    )
    private val buttons = Collections.synchronizedMap(WeakHashMap<View, ButtonSurface>())
    private val bars = Collections.synchronizedMap(WeakHashMap<ViewGroup, Unit>())
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var palette = DynamicMaterialPalette()
    private val materialKeys = setOf(
        KEY_CUSTOM_CARD_ENABLED, KEY_COMPONENT_TOP_BAR_BUTTON, KEY_CARD_BACKGROUND_MODE,
        KEY_CARD_DARK_FOLLOWS_LIGHT, KEY_LIGHT_CARD_COLOR, KEY_DARK_CARD_COLOR,
        KEY_LIGHT_FROST_COLOR, KEY_DARK_FROST_COLOR, KEY_LIGHT_CARD_BLUR, KEY_DARK_CARD_BLUR,
        KEY_LIGHT_SOFT_GLASS, KEY_DARK_SOFT_GLASS, KEY_APP_SCOPE_DISABLED, KEY_APP_COMPONENT_DISABLED,
        KEY_SETTINGS_MENU_GLASS_ENABLED,
    )
    private val materialListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == null || key in materialKeys) {
            palette = DynamicMaterialPalette.read(prefs)
            refreshButtons()
        }
    }
    // MIUIX may ask twice during one draw. Resolve preferences on change only.
    private class BarConfig(prefs: SharedPreferences) {
        val clear = prefs.getBoolean(BackgroundContract.UI_TOP_CLEAR_ENABLED, false)
        val active = clear || (prefs.getBoolean(BackgroundContract.UI_TOP_BLUR_ENABLED, true) &&
            !(prefs.getBoolean(BackgroundContract.UI_BOTTOM_GRADIENT_ENABLED, false) &&
                !prefs.getBoolean(BackgroundContract.UI_BOTTOM_CLEAR_ENABLED, false)))
        val strength = prefs.getInt(BackgroundContract.UI_TOP_BLUR_STRENGTH, 10).coerceIn(0, 100)
        val opacity = prefs.getInt(BackgroundContract.UI_TOP_BLUR_OPACITY, 100).coerceIn(0, 100)
        val buttons = prefs.getBoolean(BackgroundContract.UI_TOP_BUTTON_BACKGROUND_ENABLED, false)
    }
    @Volatile private lateinit var barConfig: BarConfig
    private val buttonListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        when (key) {
            null, BackgroundContract.UI_TOP_CLEAR_ENABLED, BackgroundContract.UI_TOP_BLUR_ENABLED,
            BackgroundContract.UI_BOTTOM_GRADIENT_ENABLED, BackgroundContract.UI_BOTTOM_CLEAR_ENABLED,
            BackgroundContract.UI_TOP_BLUR_STRENGTH, BackgroundContract.UI_TOP_BLUR_OPACITY,
            BackgroundContract.UI_TOP_BUTTON_BACKGROUND_ENABLED -> {
                barConfig = BarConfig(prefs)
                if (key == null || key == BackgroundContract.UI_TOP_BUTTON_BACKGROUND_ENABLED) refreshButtons()
                main.post { synchronized(owned) { owned.keys.toList() }.forEach { it.invalidate() } }
            }
        }
    }

    private fun refreshButtons() {
        main.post {
            synchronized(bars) { bars.keys.toList() }.forEach { bar ->
                syncButtonBackground(bar)
                syncButtons(bar)
            }
        }
    }

    private lateinit var module: XposedModule
    private var maskAlpha: Field? = null
    private var isSplit: Field? = null
    private var setType: Method? = null
    private var setMode: Method? = null
    private var setViewMode: Method? = null
    private var setGradient: Method? = null
    private var setPrimary: Method? = null
    private var getPrimary: Method? = null
    private var setButtonFloating: Method? = null
    private var phoneButtons: PhoneButtons? = null
    private var scope: SharedPreferences? = null

    fun install(value: XposedModule, loader: ClassLoader) {
        val type = runCatching { loader.loadClass(BAR) }.getOrNull() ?: return
        module = value
        setButtonFloating = runCatching {
            type.getMethod("setActionButtonFloatingState", Integer.TYPE)
                .takeIf { it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers) }
        }.getOrNull()
        val nativeSearch = setButtonFloating == null && isLegacySearchBar(type)
        isSplit = runCatching { type.instanceField("mIsSplit", "boolean") }.getOrNull()
        if (setButtonFloating == null && HookRuntime.targetPackage == BackgroundContract.PACKAGE_PHONE) {
            phoneButtons = isSplit?.let { split -> runCatching { PhoneButtons(type, split) }.getOrNull() }
        }
        scope = HookRuntime.remotePreferences(SETTINGS_APPEARANCE_PREFERENCES)
        scope?.registerOnSharedPreferenceChangeListener(materialListener)
        scope?.let { palette = DynamicMaterialPalette.read(it) }

        // 「顶栏按钮背景常驻」与顶栏遮罩是两条互不依赖的通道：即使遮罩反混淆失败（非 MIUIX
        // 布局 / 结构变化），按钮浮动这一条也必须照常生效，所以先装它，再装遮罩相关的 hook。
        val preferences = HookRuntime.preferences()
        preferences.registerOnSharedPreferenceChangeListener(buttonListener)
        barConfig = BarConfig(preferences)
        if (setButtonFloating != null || phoneButtons != null) {
            setButtonFloating?.let(::hookButtonFloating)
        } else if (!nativeSearch) {
            module.log(Log.WARN, TAG, "ActionButtonFloatingState unavailable; keeping native button state")
        }
        // onFinishInflate / onLayout 同时服务两个功能：遮罩层尺寸跟随 + 按钮浮动状态钉住。
        hookLifecycle(type)
        if (phoneButtons != null) module.log(Log.INFO, TAG, "Installed top bar compatibility: phone child buttons")
        if (nativeSearch) {
            // 搜索旧版 onDraw 仅在非 split 且允许显示背景时绘制主 Drawable，没有可替换的遮罩。
            module.log(Log.INFO, TAG, "Native top bar: primary-only search layout")
            return
        }

        setType = View::class.java.getMethod("setMiBackgroundBlurType", Int::class.javaPrimitiveType)
        setMode = View::class.java.getMethod("setMiBackgroundBlurMode", Int::class.javaPrimitiveType)
        setViewMode = View::class.java.getMethod("setMiViewBlurMode", Int::class.javaPrimitiveType)
        setGradient = View::class.java.getMethod("setBackgroundGradientBlurParams", FloatArray::class.java, Int::class.javaPrimitiveType)
        getPrimary = type.getMethod("getPrimaryBackground")
        setPrimary = type.getMethod("setPrimaryBackground", Drawable::class.java)

        val mask = namedMask(type) ?: runCatching { discoverMask(type, loader) }
            .onFailure { module.log(Log.WARN, TAG, "Action bar mask discovery failed", it) }
            .getOrNull()
        if (mask == null) {
            module.log(Log.WARN, TAG, "Action bar mask is ambiguous; leaving native bar intact")
            return
        }

        val painter = mask.painter
        val painterIsOnDraw = painter.name == "onDraw" && painter.parameterTypes.contentEquals(arrayOf(Canvas::class.java))
        type.getDeclaredMethod("onDraw", Canvas::class.java).apply { isAccessible = true }.let { method ->
            module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("dynamic-topbar:draw").intercept { chain ->
                    val bar = chain.thisObject as? ViewGroup
                    bar?.takeIf { owned.containsKey(it) }?.let(::update)
                    // Some MIUIX builds inline the mask painter into onDraw. Keep the rest of
                    // their drawing intact and suppress only the mask's animated alpha here.
                    if (painterIsOnDraw && bar != null && enabled() && owned.containsKey(bar)) {
                        val alpha = mask.alpha
                        val original = alpha.getFloat(bar)
                        try {
                            alpha.setFloat(bar, 0f)
                            chain.proceed()
                        } finally {
                            alpha.setFloat(bar, original)
                        }
                    } else {
                        chain.proceed()
                    }
                }
        }
        if (!painterIsOnDraw) {
            module.hook(painter).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("dynamic-topbar:mask").intercept { chain ->
                    val bar = chain.thisObject as? ViewGroup
                    if (bar != null && enabled() && owned.containsKey(bar)) null else chain.proceed()
                }
        }
        // Both interceptors must have installed successfully before inflate can take ownership.
        maskAlpha = mask.alpha
    }

    /**
     * 顶栏按钮背景常驻。原厂只有列表下拉、顶栏遮罩出现时才会把按钮切到浮动（胶囊材质底），
     * 这里把 ActionBarContainer 的按钮浮动状态钉死为 1：
     * - 拦截 `setActionButtonFloatingState(int)` 本身，应用后续任何一次写状态都被改写成 1；
     * - 钉住后原厂内部 `mActionButtonFloatingState != -1` 的分支会自动跳过自动判定，
     *   所以滚动状态变化不会再把它改回 0。
     */
    private fun hookButtonFloating(method: Method) {
        module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
            .setId("dynamic-topbar:button-floating").intercept { chain ->
                val result = if (buttonBackgroundEnabled()) {
                    // 参数是 int，必须按 Array<Any?> 装箱传入，直接用 arrayOf(1) 会因数组不变型编译失败。
                    chain.proceed(arrayOf<Any?>(FLOATING_ON))
                } else {
                    chain.proceed()
                }
                (chain.thisObject as? ViewGroup)?.let(::syncButtons)
                result
            }
    }

    private fun hookLifecycle(type: Class<*>) {
        type.getDeclaredMethod("onFinishInflate").apply { isAccessible = true }.let { method ->
            module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                .setId("dynamic-topbar:inflate").intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? ViewGroup)?.let { bar ->
                        bars[bar] = Unit
                        // 遮罩层只在反混淆成功后才有意义，避免给非 MIUIX 结构多挂一个子 View。
                        if (maskAlpha != null && runCatching { isSplit?.getBoolean(bar) }.getOrNull() != true) ensure(bar)
                        syncButtonBackground(bar)
                        syncButtons(bar)
                    }
                    result
                }
        }
        type.getDeclaredMethod("onLayout", Boolean::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }
            .let { method ->
                module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("dynamic-topbar:layout").intercept { chain ->
                        val result = chain.proceed()
                        (chain.thisObject as? ViewGroup)?.let { bar ->
                            owned[bar]?.blur?.get()?.layout(0, 0, bar.width, bar.height)
                            syncButtonBackground(bar)
                            syncButtons(bar)
                        }
                        result
                    }
            }
    }

    /**
     * 按当前开关把按钮浮动状态推到 [bar]。开关切换后下一帧布局即生效：开启 → 钉 1，
     * 关闭 → 交还 -1 让原厂重新接管（原厂会在下次展开/滚动事件里把按钮收回非浮动）。
     */
    private fun syncButtonBackground(bar: ViewGroup) {
        val method = setButtonFloating
        val fallback = phoneButtons
        if (method == null && fallback == null) return
        val wanted = buttonBackgroundEnabled()
        val pin = synchronized(floatingPins) {
            floatingPins[bar] ?: if (wanted) FloatingPin().also { floatingPins[bar] = it } else return
        }
        if (pin.failed || pin.applied == wanted) return
        try {
            if (method != null) method.invoke(bar, if (wanted) FLOATING_ON else FLOATING_AUTO)
            else if (fallback?.set(bar, wanted) != true) {
                pin.failed = true
                return
            }
            pin.applied = wanted
        } catch (error: Throwable) {
            pin.failed = true
            module.log(Log.WARN, TAG, "Button floating state unavailable on ${bar.javaClass.name}", error)
        }
    }

    private fun Class<*>.instanceField(name: String, expected: String): Field =
        getDeclaredField(name).apply {
            require(type.name == expected && !Modifier.isStatic(modifiers))
            isAccessible = true
        }

    private fun Class<*>.instanceVoid(name: String, vararg params: Class<*>): Method =
        getDeclaredMethod(name, *params).apply {
            require(returnType == Void.TYPE && !Modifier.isStatic(modifiers))
            isAccessible = true
        }

    // 电话的 R8 仅删除了容器 setter。按原 setter 的顺序更新可见的上下文栏和主栏，
    // 不调用还会分发遮罩事件的 dispatchOverlayMaskAndFloatingState，不碰其他模块钉住的状态。
    private class PhoneButtons(type: Class<*>, private val split: Field) {
        private val state = type.instanceField("mActionButtonFloatingState", "int").apply {
            require(!Modifier.isFinal(modifiers))
        }
        private val mask = type.instanceField("mShouldDrawOverlayMask", "boolean")
        private val normal = type.instanceField("mActionBarView", "miuix.appcompat.internal.app.widget.ActionBarView")
        private val contextual = type.instanceField("mActionBarContextView", "miuix.appcompat.internal.app.widget.ActionBarContextView")
        private val updateNormal = normal.type.instanceVoid("updateActionButtonFloatingState", java.lang.Boolean.TYPE)
        private val updateContextual = contextual.type.instanceVoid("updateActionButtonFloatingState", java.lang.Boolean.TYPE)

        fun set(bar: ViewGroup, on: Boolean): Boolean {
            val expected = if (on) FLOATING_AUTO else FLOATING_ON
            if (split.getBoolean(bar) || state.getInt(bar) != expected) return false
            val normalView = normal.get(bar) as? View ?: return false
            val contextView = (contextual.get(bar) as? View)?.takeIf { it.visibility == View.VISIBLE }
            val auto = mask.getBoolean(bar)
            state.setInt(bar, if (on) FLOATING_ON else FLOATING_AUTO)
            try {
                if (contextView != null) updateContextual.invoke(contextView, on || auto)
                updateNormal.invoke(normalView, on || auto)
            } catch (error: Throwable) {
                state.setInt(bar, FLOATING_AUTO)
                if (contextView != null) runCatching { updateContextual.invoke(contextView, auto) }
                runCatching { updateNormal.invoke(normalView, auto) }
                throw error
            }
            return true
        }
    }

    private fun isLegacySearchBar(type: Class<*>): Boolean {
        if (HookRuntime.targetPackage != "com.android.quicksearchbox") return false
        return runCatching {
            type.instanceVoid("setActionBarBlur", Boolean::class.javaObjectType)
            type.instanceVoid("setActionBarBlurByNestedScrolled", java.lang.Boolean.TYPE)
            type.getDeclaredMethod("getPrimaryBackground").returnType == Drawable::class.java &&
                type.getDeclaredMethod("getSplitCollapsedHeight").returnType == Integer.TYPE &&
                runCatching { type.getDeclaredMethod("getMaskExtraHeight") }.exceptionOrNull() is NoSuchMethodException
        }.getOrDefault(false)
    }

    private class Mask(val painter: Method, val alpha: Field)

    private fun namedMask(type: Class<*>): Mask? {
        if (isSplit == null) return null
        return runCatching {
            val painter = type.instanceVoid("drawOverlayMask", Canvas::class.java)
            require(Modifier.isPrivate(painter.modifiers))
            type.instanceVoid("drawOverlayMaskIfNeeded", Canvas::class.java)
            type.instanceVoid("animateMaskAlpha", java.lang.Boolean.TYPE, java.lang.Boolean.TYPE)
            type.instanceField("mMaskColor", "int")
            val alpha = type.instanceField("mMaskAlpha", "float")
            require(!Modifier.isFinal(alpha.modifiers))
            Mask(painter, alpha)
        }.getOrNull()
    }

    private fun discoverMask(type: Class<*>, loader: ClassLoader): Mask? {
        System.loadLibrary("dexkit")
        DexKitBridge.create(loader, false).use { bridge ->
            val data = bridge.getClassData(type) ?: return null
            val painters = data.methods.filter { method ->
                method.returnTypeName == "void" && method.paramTypeNames == listOf("android.graphics.Canvas") &&
                    method.invokes.any { it.className == "android.graphics.Canvas" && it.name == "drawPath" } &&
                    method.invokes.any { it.className == BAR && it.name == "getCollapsedHeight" }
            }
            if (painters.size != 1) return null
            val painter = painters.single()
            val fields = painter.usingFields.map { it.field }.filter { field ->
                field.className == BAR && field.typeName == "float" &&
                    field.writers.any { writer ->
                        writer.invokes.any {
                            it.className == "android.animation.ValueAnimator" && it.name == "getAnimatedValue"
                        }
                    }
            }.distinctBy { it.descriptor }
            if (fields.size != 1) return null
            val alpha = fields.single().getFieldInstance(loader).apply { isAccessible = true }
            return Mask(painter.getMethodInstance(loader).apply { isAccessible = true }, alpha)
        }
    }

    /** 软件作用域：被用户排除的包不接管（与其它动态通道一致）。 */
    private fun enabled(config: BarConfig = barConfig): Boolean =
        config.active && HookRuntime.targetPackage !in palette.disabledPackages

    /** 顶栏按钮背景常驻只在顶栏按钮组件启用时生效（含软件作用域的整包/按组件开关）。 */
    private fun buttonBackgroundEnabled(): Boolean =
            (!BackgroundContract.isSettingsOwnedPackage(HookRuntime.targetPackage) ||
            BackgroundApplier.settingsMenuGlassEnabled()) &&
        palette.enabledFor(HookRuntime.targetPackage, ComponentKeys.TOP_BAR_BUTTON) &&
            barConfig.buttons

    /** Only MIUIX's floating button surfaces inside this ActionBarContainer are replaced. */
    private fun syncButtons(bar: ViewGroup) {
        val config = palette
        val active = config.enabledFor(HookRuntime.targetPackage, ComponentKeys.TOP_BAR_BUTTON)
        if (!active && buttons.isEmpty()) return
        fun visit(view: View) {
            if (view !== bar && isTopBarButton(view)) {
                applyButton(view, config, active)
                return
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
        visit(bar)
    }

    private fun isTopBarButton(view: View): Boolean {
        val name = view.javaClass.name
        if (name == "miuix.appcompat.internal.view.menu.action.EndActionMenuItemView") return true
        // MIUIX draws floating backgrounds on the icon ImageViews in the action bar's
        // HomeView / ActionBarView / ActionBarContextView, but not on unrelated nested icons.
        return view is android.widget.ImageView && (view.parent as? View)?.javaClass?.name in setOf(
            "miuix.appcompat.internal.app.widget.ActionBarView\$HomeView",
            "miuix.appcompat.internal.app.widget.ActionBarView",
            "miuix.appcompat.internal.app.widget.ActionBarContextView",
        )
    }

    private fun applyButton(view: View, config: DynamicMaterialPalette, active: Boolean) {
        val previous = buttons[view]
        val current = view.background
        if (!active || current == null) {
            if (previous != null) restoreButton(view, previous)
            return
        }
        val signature = 31 * config.hashCode() +
            (view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
        if (previous != null && current === previous.replacement && previous.signature == signature) {
            if (!previous.materialApplied && view.isAttachedToWindow) {
                previous.materialApplied = applyButtonMaterial(view, config)
            }
            return
        }
        if (previous != null) restoreButton(view, previous)
        val original = if (current === previous?.replacement) previous.original else current
        val dark = !config.darkFollowsLight && view.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val tint = when (config.mode) {
            CARD_BACKGROUND_FROST, CARD_BACKGROUND_SOFT_GLASS ->
                if (dark) config.darkFrost else config.lightFrost
            else -> if (dark) config.dark else config.light
        }
        val replacement = runCatching {
            if (original.javaClass.name == "miuix.appcompat.internal.graphics.drawable.RoundStateDrawable") {
                val radius = original.javaClass.getMethod("getCornerRadius").invoke(original) as Float
                original.javaClass.getConstructor(Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
                    Float::class.javaPrimitiveType).newInstance(tint, dark, radius) as Drawable
            } else original.constantState?.newDrawable(view.resources, view.context.theme)?.mutate()
        }.getOrNull() ?: return
        val prepared = runCatching { if (config.mode == CARD_BACKGROUND_SOFT_GLASS) {
            // The shader owns both refraction and transparency; keep the native rounded outline.
            if (replacement.javaClass.name == "miuix.smooth.SmoothContainerDrawable2") {
                replacement.javaClass.getMethod("setChildDrawable", Drawable::class.java)
                    .invoke(replacement, android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            } else if (replacement.javaClass.name == "miuix.appcompat.internal.graphics.drawable.RoundStateDrawable") {
                replacement.javaClass.getMethod("setColor", Int::class.javaPrimitiveType)
                    .invoke(replacement, Color.TRANSPARENT)
            } else replacement.setColorFilter(Color.TRANSPARENT, PorterDuff.Mode.SRC_IN)
        } else if (replacement.javaClass.name == "miuix.appcompat.internal.graphics.drawable.RoundStateDrawable") {
            replacement.javaClass.getMethod("setColor", Int::class.javaPrimitiveType).invoke(replacement, tint)
        } else replacement.setColorFilter(tint, PorterDuff.Mode.SRC_IN)
        }.isSuccess
        if (!prepared) return
        view.background = replacement
        val surface = ButtonSurface(original, replacement, signature)
        buttons[view] = surface
        surface.materialApplied = applyButtonMaterial(view, config)
    }

    private fun applyButtonMaterial(view: View, config: DynamicMaterialPalette): Boolean {
        if (!view.isAttachedToWindow || !view.isHardwareAccelerated) return false
        val dark = !config.darkFollowsLight && view.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val density = view.resources.displayMetrics.density
        return when (config.mode) {
            CARD_BACKGROUND_SOFT_GLASS -> DynamicSoftGlassDrawable.applyToView(
                view, if (dark) config.darkFrost else config.lightFrost,
                if (dark) config.darkGlass else config.lightGlass, density,
            )
            CARD_BACKGROUND_FROST -> DynamicFrostDrawable.applyToView(
                view, if (dark) config.darkBlur else config.lightBlur, density,
            )
            else -> true
        }
    }

    private fun restoreButton(view: View, surface: ButtonSurface) {
        DynamicSoftGlassDrawable.clearFromView(view)
        DynamicFrostDrawable.clearFromView(view)
        if (view.background === surface.replacement) view.background = surface.original
        buttons.remove(view)
    }

    private fun ensure(bar: ViewGroup): State {
        owned[bar]?.let { if (it.blur.get()?.parent === bar) return it }
        val child = View(bar.context).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.INVISIBLE
        }
        // MIUIX split bars measure their height from the tallest child. Never attach
        // this overlay to a known split bar; on builds without mIsSplit, use a
        // zero-size measured child and size it to the real bar in onLayout instead.
        val size = if (isSplit != null) ViewGroup.LayoutParams.MATCH_PARENT else 0
        bar.addView(child, 0, ViewGroup.LayoutParams(size, size))
        return State(java.lang.ref.WeakReference(child)).also { owned[bar] = it }
    }

    private fun update(bar: ViewGroup) {
        val state = ensure(bar)
        val blur = state.blur.get() ?: return
        val config = barConfig
        if (!enabled(config)) {
            if (state.cleared) {
                if (getPrimary?.invoke(bar) == null) setPrimary?.invoke(bar, state.original)
                state.cleared = false
                state.original = null
            }
            hide(state)
            return
        }
        val clear = config.clear
        // Do not remove the native fill unless its mask painter has been identified too.
        if (maskAlpha == null) return
        if (!state.cleared) {
            state.original = getPrimary?.invoke(bar) as? Drawable
            state.cleared = true
        }
        if (getPrimary?.invoke(bar) != null) setPrimary?.invoke(bar, null)

        val strength = config.strength
        val opacity = config.opacity
        val fraction = (maskAlpha?.getFloat(bar) ?: 0f).coerceIn(0f, 1f)
        val radius = if (clear) 0f else min(strength * bar.resources.displayMetrics.density, bar.height * .5f)
        val alpha = if (clear) 0f else fraction * opacity / 100f
        if (radius <= 0f || bar.height <= 0) {
            hide(state)
            return
        }
        if (alpha <= 0f) {
            // Scrolling frequently drives the mask alpha through zero. Tearing down
            // the gradient render node at that boundary can race the bottom gradient
            // on RenderThread; keep its blur configuration and only fade it out.
            if (state.lastAlpha != 0f) {
                blur.alpha = 0f
                state.lastAlpha = 0f
            }
            return
        }
        if (state.lastRadius != radius || state.lastHeight != bar.height) {
            setMode?.invoke(blur, 1)
            setViewMode?.invoke(blur, 1)
            setType?.invoke(blur, 2)
            setGradient?.invoke(blur, floatArrayOf(0f, 0f, radius, 0f, bar.height.toFloat(), 0f), 1)
            state.lastRadius = radius
            state.lastHeight = bar.height
        }
        if (state.lastAlpha != alpha) {
            blur.alpha = alpha
            state.lastAlpha = alpha
        }
        if (blur.visibility != View.VISIBLE) blur.visibility = View.VISIBLE
    }

    private fun hide(state: State) {
        val blur = state.blur.get() ?: return
        if (state.lastRadius >= 0f) {
            setType?.invoke(blur, 0)
            setViewMode?.invoke(blur, 0)
            setMode?.invoke(blur, 0)
            state.lastRadius = -1f
            state.lastHeight = -1
        }
        state.lastAlpha = 0f
        if (blur.visibility != View.INVISIBLE) blur.visibility = View.INVISIBLE
    }
}
