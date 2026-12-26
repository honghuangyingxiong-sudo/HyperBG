package com.ciallo.hyperbackground

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.TypedArray
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.ciallo.hyperbackground.appearance.ComponentKeys
import com.ciallo.hyperbackground.appearance.KEY_APP_COMPONENT_DISABLED
import com.ciallo.hyperbackground.appearance.KEY_APP_SCOPE_DISABLED
import com.ciallo.hyperbackground.appearance.KEY_COMPONENT_GLOBAL_WALLPAPER
import com.ciallo.hyperbackground.appearance.KEY_COMPONENT_LAYOUT_CLEANUP
import com.ciallo.hyperbackground.appearance.KEY_SETTINGS_MENU_GLASS_ENABLED
import com.ciallo.hyperbackground.appearance.SETTINGS_APPEARANCE_PREFERENCES
import com.ciallo.hyperbackground.dialpad.DialpadBackgroundController
import com.ciallo.hyperbackground.dialpad.DialpadBackdropView
import com.ciallo.hyperbackground.dynamic.card.DynamicCardBackgroundHook
import com.ciallo.hyperbackground.dynamic.card.DynamicCardMaterialHook
import com.ciallo.hyperbackground.dynamic.material.DynamicSoftGlassDrawable
import com.ciallo.hyperbackground.util.callMethod
import com.ciallo.hyperbackground.util.getAdditionalInstanceField
import com.ciallo.hyperbackground.util.getObjectField
import com.ciallo.hyperbackground.util.removeAdditionalInstanceField
import com.ciallo.hyperbackground.util.setAdditionalInstanceField
import java.util.ArrayList
import java.util.IdentityHashMap

object BackgroundApplier {
    // RecyclerView.onDraw paints decorations before dispatchDraw paints its children.
    // Mark only a list that already owns these surfaces, never retain its Activity here.
    private const val SECURITY_MASK = "hyperbg.security.cardMask"
    internal fun securityCardMask(host: ViewGroup): View? =
        (host.getAdditionalInstanceField(SECURITY_MASK) as? java.lang.ref.WeakReference<*>)?.get() as? View
    // Namespace Xposed additional fields with the stable application id so sessions cannot
    // collide with another module using similar field names inside the hooked process.
    private val FIELD_PREFIX = BuildConfig.APPLICATION_ID + ".hook."
    private val HOME_SESSION = FIELD_PREFIX + "home.session"
    private val HOME_FONT_OVERRIDE = FIELD_PREFIX + "home.font.override"
    private val GLOBAL_SESSION = FIELD_PREFIX + "global.session"
    private val DEVICE_SESSION = FIELD_PREFIX + "device.session"
    private val CONTACTS_SESSION = FIELD_PREFIX + "contacts.session"
    private val MMS_SESSION = FIELD_PREFIX + "mms.session"
    private val MMS_CHAT_SESSION = FIELD_PREFIX + "mms.chat.session"
    private val MMS_CHAT_SOURCE_DIAG = FIELD_PREFIX + "mms.chat.source.diag"
    private val CONTACTS_RESCAN = FIELD_PREFIX + "contacts.rescan"
    private val CONTACTS_ADAPT_AT = FIELD_PREFIX + "contacts.adapt.at"
    private val CONTACTS_ADAPT_DIRTY = FIELD_PREFIX + "contacts.adapt.dirty"
    private val MMS_RESCAN = FIELD_PREFIX + "mms.rescan"
    private val MMS_ADAPT_AT = FIELD_PREFIX + "mms.adapt.at"
    private val MMS_ADAPT_DIRTY = FIELD_PREFIX + "mms.adapt.dirty"
    // 联系人详情页容器背景的原值。
    private val CONTACTS_BG_SAVED = FIELD_PREFIX + "contacts.bg.saved"
    // 缓存联系人进程内的资源 id（进程内固定），避免每次布局回调都走 getIdentifier 慢查询。-1=未解析。
    private var contactsBgViewId = -1
    private val DEVICE_ACTIVE = FIELD_PREFIX + "device.active"
    private val ORIGINAL_TEXT_COLOR = FIELD_PREFIX + "original.text.color"
    private val GLOBAL_DIAGNOSTIC = FIELD_PREFIX + "global.diagnostic"
    /** Set only while a secondary settings page owns this Activity. */
    private val SECONDARY_READABILITY_ACTIVE = FIELD_PREFIX + "secondary.readability.active"

    /**
     * 「全局壁纸」通道的开关快照：组件作用域的总开关 + 软件作用域的整包/按组件禁用集合。
     * 读的是 settings_appearance 的远端 SharedPreferences，跨进程读取开销大，所以进程内缓存，
     * 并挂变更监听刷新（与动态材质同一套键）。
     */
    private data class GlobalWallpaperConfig(
        val enabled: Boolean = true,
        val cleanupEnabled: Boolean = false,
        val disabledPackages: Set<String> = emptySet(),
        val disabledComponents: Set<String> = emptySet(),
    )

    @Volatile
    private var globalWallpaperCache: GlobalWallpaperConfig? = null
    private var globalWallpaperPrefs: SharedPreferences? = null

    @Volatile
    private var settingsMenuGlassCache: Boolean? = null
    private var settingsMenuGlassPrefs: SharedPreferences? = null

    private val settingsMenuGlassListener =
        SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == null || key == KEY_SETTINGS_MENU_GLASS_ENABLED) {
                settingsMenuGlassCache = prefs.getBoolean(KEY_SETTINGS_MENU_GLASS_ENABLED, false)
            }
        }

    private val globalWallpaperListener =
        SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == null || key == KEY_COMPONENT_GLOBAL_WALLPAPER ||
                key == KEY_COMPONENT_LAYOUT_CLEANUP ||
                key == KEY_APP_SCOPE_DISABLED || key == KEY_APP_COMPONENT_DISABLED
            ) {
                globalWallpaperCache = readGlobalWallpaper(prefs)
            }
        }

    private fun readGlobalWallpaper(prefs: SharedPreferences) = GlobalWallpaperConfig(
        enabled = prefs.getBoolean(KEY_COMPONENT_GLOBAL_WALLPAPER, true),
        cleanupEnabled = prefs.getBoolean(KEY_COMPONENT_LAYOUT_CLEANUP, false),
        disabledPackages = prefs.getStringSet(KEY_APP_SCOPE_DISABLED, emptySet())
            ?.toSet().orEmpty(),
        disabledComponents = prefs.getStringSet(KEY_APP_COMPONENT_DISABLED, emptySet())
            ?.toSet().orEmpty(),
    )

    private fun globalWallpaperConfig(): GlobalWallpaperConfig {
        globalWallpaperCache?.let { return it }
        val prefs = HookRuntime.remotePreferences(SETTINGS_APPEARANCE_PREFERENCES)
            ?: return GlobalWallpaperConfig()
        val loaded = readGlobalWallpaper(prefs)
        if (globalWallpaperPrefs == null) {
            globalWallpaperPrefs = prefs
            prefs.registerOnSharedPreferenceChangeListener(globalWallpaperListener)
        }
        globalWallpaperCache = loaded
        return loaded
    }

    /** Settings glass is an explicit opt-in and defaults to the native Settings surfaces. */
    internal fun settingsMenuGlassEnabled(): Boolean {
        settingsMenuGlassCache?.let { return it }
        val prefs = HookRuntime.remotePreferences(SETTINGS_APPEARANCE_PREFERENCES)
            ?: return false
        val loaded = prefs.getBoolean(KEY_SETTINGS_MENU_GLASS_ENABLED, false)
        if (settingsMenuGlassPrefs !== prefs) {
            settingsMenuGlassPrefs?.unregisterOnSharedPreferenceChangeListener(settingsMenuGlassListener)
            settingsMenuGlassPrefs = prefs
            prefs.registerOnSharedPreferenceChangeListener(settingsMenuGlassListener)
        }
        settingsMenuGlassCache = loaded
        return loaded
    }

    internal fun settingsMenuGlassEnabledFor(packageName: String?): Boolean =
        !BackgroundContract.isSettingsOwnedPackage(packageName) || settingsMenuGlassEnabled()

    /**
     * 「全局壁纸」是否对该进程生效：组件作用域总开关 → 软件作用域整包开关 → 该包该组件的单独开关。
     * 包名为空（框架进程未上报）时只受总开关约束。
     */
    private fun wallpaperBlockReason(pkg: String): String? {
        val config = globalWallpaperConfig()
        if (!config.enabled) return "WALLPAPER_OFF"
        if (BackgroundContract.isSettingsOwnedPackage(pkg) && !settingsMenuGlassEnabled()) return "GLASS_OFF"
        if (pkg in config.disabledPackages) return "APP_DISABLED"
        return if (ComponentKeys.encode(ComponentKeys.GLOBAL_WALLPAPER, pkg) in config.disabledComponents)
            "COMPONENT_OFF" else null
    }

    private fun layoutCleanupAllowedFor(packageName: String): Boolean {
        val config = globalWallpaperConfig()
        return config.cleanupEnabled && config.enabled && packageName !in config.disabledPackages &&
            ComponentKeys.encode(ComponentKeys.GLOBAL_WALLPAPER, packageName) !in config.disabledComponents &&
            ComponentKeys.encode(ComponentKeys.LAYOUT_CLEANUP, packageName) !in config.disabledComponents
    }

    fun applyHome(activity: Activity?) {
        if (activity == null || activity.isDestroyed || activity.isFinishing) return
        applyLayer(activity, BackgroundContract.HOME, HOME_SESSION, true)
        applyFontMode(activity)
    }

    fun stopHome(activity: Activity?) {
        stopLayer(activity, HOME_SESSION)
    }

    fun applyGlobal(activity: Activity?) {
        if (activity == null) return
        val reason = globalSkipReason(activity)
        if (reason != null) {
            diagnostic(activity, "skip " + activity.javaClass.name + " reason=" + reason)
            removeGlobal(activity)
            return
        }
        applyLayer(activity, BackgroundContract.GLOBAL, GLOBAL_SESSION, false)
    }

    /** True when this Activity is actually rendered by the generic/global background channel. */
    fun usesGlobalBackground(activity: Activity?): Boolean =
        activity != null && globalSkipReason(activity) == null

    /** Fast path used after the first frame to avoid repeating structural page detection. */
    fun hasGlobalBackground(activity: Activity?): Boolean {
        if (activity == null) return false
        val session = activity.getAdditionalInstanceField(GLOBAL_SESSION) as? LayerSession
            ?: return false
        return !session.media.isDisposed && session.media.parent != null
    }

    fun stopGlobal(activity: Activity?) {
        stopLayer(activity, GLOBAL_SESSION)
    }

    fun destroyGlobal(activity: Activity?) {
        removeGlobal(activity)
        if (activity?.javaClass?.name == "com.android.settings.MiuiSettings") {
            activity.removeAdditionalInstanceField(HOME_FONT_OVERRIDE)
            val session = activity.getAdditionalInstanceField(HOME_SESSION) as? LayerSession ?: return
            runCatching { removeLayer(activity, HOME_SESSION, session) }
                .onFailure { log("destroyHome", it) }
        }
    }

    // 通讯录与拨号主界面（PeopleActivity，拨号盘/联系人共用同一 Activity）独立背景通道。
    fun applyContacts(activity: Activity?) {
        if (activity == null) return
        if (!matchesContactsSettings(activity.javaClass.name)) {
            removeContacts(activity)
            return
        }
        applyLayer(activity, BackgroundContract.CONTACTS, CONTACTS_SESSION, false)
        DialpadBackgroundController.refresh(activity)
        adaptContactsSurfaces(activity, false)
        installContactsSurfaceRescan(activity)
    }

    // 拨号盘 / 列表适配：
    //  1) 拨号盘背景板（dialer_background_view，背景是 dialer_background_new 9-patch，浅/深色都不透明）
    //     整体设 alpha 让背景透出，同时不碰装数字键的 dialpad_container，保证按键清晰可读。
    //  2) 联系人列表遮挡背景的不透明中性色（黑/白/灰）背景层——深色下现有逻辑已透出，但浅色下列表
    //     条目（HyperCellLayout content_layout）、列表容器（drawer_layout）等会铺满不透明白，挡住背景。
    //     遍历视图树，对「不透明中性色」背景的 View 清除背景（深浅通吃），保留半透明卡片/渐变遮罩不动。
    //     列表条目随 RecyclerView 滚动复用重建，靠常驻布局监听持续补清。
    // throttled=true 时对高频布局回调做 200ms 节流，避免滚动列表时反复无谓执行。
    private fun adaptContactsSurfaces(activity: Activity, throttled: Boolean) {
        try {
            if (throttled) {
                val last = activity.getAdditionalInstanceField(CONTACTS_ADAPT_AT) as? Long
                val now = SystemClock.uptimeMillis()
                if (last != null && now - last < 200L) return
                activity.setAdditionalInstanceField(CONTACTS_ADAPT_AT, now)
            }
            contactsSampledColors.clear()

            val enabled = HookRuntime.preferences().getBoolean(BackgroundContract.CONTACTS_SURFACE_ADAPT, true)

            // 资源 id 进程内固定，只解析一次后缓存复用。
            if (contactsBgViewId == -1) contactsBgViewId = resolveId(activity, "dialer_background_view")

            // 拨号盘的透明度 / 自定义背景全部由 DialpadBackgroundController（Hook DialpadLayout.onFinishInflate）
            // 在首帧前一次性处理，这里不再逐帧 setAlpha——否则会与 inflate 时的设置反复抢夺、造成闪屏，
            // 且逐帧 setAlpha 也会把自定义模式下归零的原生底又冒出来盖住自定义图。此处仅取 bgView 句柄用于
            // 下面遍历清除时跳过它及其整棵子树（含自定义 media / 9-patch 原生底）。
            val bgView = if (contactsBgViewId == 0) null else activity.findViewById<View>(contactsBgViewId)

            // 只从内容层（android.R.id.content）往下清，绝不碰 DecorView / content_parent 等窗口级
            // 顶层容器——那些不透明中性底是整个窗口的“实底”，抹成透明会让多任务缩放动画时穿透看到
            // 底层桌面/上个应用（频闪），且破坏页面明度层次（观感变暗变平）。
            // 同时跳过拨号盘背景板 bgView 及其子树：它由上面的 setAlpha 专门调透明度，若被通用中性底
            // 清除逻辑把背景换成透明，setAlpha 滑块就再无视觉效果（键盘恒定透明），即透明度调节失效。
            val content = activity.findViewById<View>(android.R.id.content)
            if (content != null) adaptContactsOpaqueSurfaces(content, enabled, content, bgView)

            // 联系人详情页（PeopleDetailActivity）的头像虚化底 / 滚动 / 内容容器背景是非中性色
            // （头像模糊或主题色），通用中性底扫描清不掉；这里随重扫描一并清成透明，让模块背景透出。
            if (enabled) {
                clearContactsDetailSurface(activity, "container_layout")
                clearContactsDetailSurface(activity, "zoom_scrollview")
                clearContactsDetailSurface(activity, "content_container")
            }

            // 搜索是 Miuix SearchActionMode 拉起的覆盖层（ContactsSearchFragment 的 DispatchFrameLayout），
            // 挂在 DecorView 下、android.R.id.content 之外，故上面按 content 收窄的遍历扫不到它——搜索后
            // 结果列表里某层不透明白容器会挡住背景（上半白、下半透出的分界即源于此）。这里按 Miuix 框架
            // id search_mask 从 DecorView 定位该覆盖层，只清其内部子树（跳过 mask 自身：那是设计用的搜索
            // 遮罩层，且清它无意义），把搜索结果列表里的不透明中性底一并透出。search_mask 未出现时（未进入
            // 搜索）findViewById 返回 null，直接跳过。
            val decor = activity.window?.decorView
            if (decor != null) {
                val maskId = resolveFrameworkId(activity, "search_mask")
                val searchMask = if (maskId == 0) null else decor.findViewById<View>(maskId)
                if (searchMask is ViewGroup) {
                    for (i in 0 until searchMask.childCount) {
                        adaptContactsOpaqueSurfaces(searchMask.getChildAt(i), enabled, null, bgView)
                    }
                }
            }
        } catch (error: Throwable) {
            log("adaptContactsSurfaces", error)
        }
    }

    // 解析 Miuix / 框架层的资源 id（如 search_mask）。这些 id 定义在 miuix appcompat 库里，运行期在
    // 联系人进程内以其包名注册，用 getIdentifier 查询；查不到返回 0。
    private fun resolveFrameworkId(activity: Activity, name: String): Int {
        return try {
            val id = activity.resources.getIdentifier(name, "id", activity.packageName)
            if (id != 0) id else activity.resources.getIdentifier(name, "id", "android")
        } catch (_: Throwable) {
            0
        }
    }

    // 递归遍历：enabled 时把采样为「不透明中性色（黑/白/灰）」的背景替换为透明占位（清前把原背景存到
    // 该 View 的 Xposed 附加字段以便还原），disabled 时还原。只处理不透明中性色，半透明卡片/渐变遮罩
    // （如 #b3000000 输入框、#80ffffff 渐变、#cc000000）不动，保留其层次；全透明背景（#0）本就不挡，跳过。
    // contentRoot 是 android.R.id.content 本身——它是内容层实底，透明化会让整页失去底色、动画时穿透，
    // 故跳过其自身背景，只清它内部的列表条目/容器等中间层。
    // skip 是拨号盘背景板 dialer_background_view——由 setAlpha 专门处理，跳过其自身及整棵子树，
    // 避免其 9-patch 背景被清成透明导致透明度滑块失效。
    // 关键：用透明 ColorDrawable 占位而非 setBackground(null)——列表条目随 RecyclerView 复用滚动，
    // 若清成 null 会失去覆盖整块区域的背景，硬件加速脏区重绘无法擦除上一帧内容而留下残影/拖拽；
    // 保留一个铺满的透明背景即可让绘制系统正常重绘，同时背景仍透出。
    private fun adaptContactsOpaqueSurfaces(view: View?, enabled: Boolean, contentRoot: View?, skip: View?) {
        if (view == null || view === skip ||
            view.getAdditionalInstanceField(DialpadBackdropView.OWNED_VIEW_FIELD) == true ||
            isTransientPopup(view)) return
        if (view !== contentRoot) {
            try {
                if (enabled) {
                    val bg = view.background
                    if (bg != null && isOpaqueNeutralSurface(bg)) {
                        makeTransparent(bg)
                    }
                } else {
                    restoreTransparent(view.background)
                }
            } catch (_: Throwable) {
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                adaptContactsOpaqueSurfaces(view.getChildAt(i), enabled, contentRoot, skip)
            }
        }
    }

    // StickyRecyclerHeadersDecoration 将字母分组标题缓存为独立 View，直接绘制到
    // BaseRecyclerView 的 Canvas；它不是列表子 View，常规递归和 setBackground 回调都找不到。
    fun adaptContactsPinnedHeader(header: View) {
        if (header.javaClass.name != "com.android.contacts.list.ContactListPinnedHeaderView") return
        val activity = findActivity(header.context) ?: return
        if (activity.packageName != BackgroundContract.PACKAGE_CONTACTS ||
            !matchesContactsSettings(activity.javaClass.name)) return
        val enabled = HookRuntime.preferences().getBoolean(BackgroundContract.CONTACTS_SURFACE_ADAPT, true)
        // 只处理该标题自身及其文字底色，不触及 RecyclerView 或其它悬浮窗。
        adaptContactsOpaqueSurfaces(header, enabled, null, null)
    }

    // 供 View.setBackground hook 回调调用：item 重绑时一定会 setBackground，在调用后立即清除
    // 不透明中性色底色，避免等全局布局/绘制前扫描的延迟白块。只处理联系人 content 子树内、且非
    // 拨号盘背景板的 view；它由独立的拨号盘控制器管理，不参与列表背景透明化。
    fun onViewBackgroundChanged(view: View?) {
        if (view == null || view.getAdditionalInstanceField(DialpadBackdropView.OWNED_VIEW_FIELD) == true) return
        try {
            if (!HookRuntime.preferences().getBoolean(BackgroundContract.CONTACTS_SURFACE_ADAPT, true)) return
            val activity = findActivity(view.context) ?: return
            if (!matchesContactsSettings(activity.javaClass.name)) return
            val content = activity.findViewById<View>(android.R.id.content) ?: return
            if (!isDescendant(view, content) || isTransientPopup(view)) return
            // 跳过拨号盘背景板及其子树（由 setAlpha 专门处理）。
            val bgViewId = resolveId(activity, "dialer_background_view")
            if (bgViewId != 0) {
                val bgView = activity.findViewById<View>(bgViewId)
                if (bgView != null && isDescendant(view, bgView)) return
            }
            val bg = view.background
            if (bg != null && isOpaqueNeutralSurface(bg)) {
                makeTransparent(bg)
                view.invalidate()
            }
        } catch (_: Throwable) {
        }
    }

    // 把 drawable 设为完全透明：给 StateListDrawable 的所有状态、LayerDrawable 的所有层都套上
    // colorFilter。只设当前状态的 colorFilter/alpha 会在状态切换后失效（滑动时 pressed 态显示原色）。
    private val transparentFilter = android.graphics.PorterDuffColorFilter(
        0, android.graphics.PorterDuff.Mode.SRC_OUT)

    private fun makeTransparent(bg: android.graphics.drawable.Drawable) {
        try {
            bg.mutate().colorFilter = transparentFilter
            when (bg) {
                is android.graphics.drawable.StateListDrawable -> {
                    for (i in 0 until bg.stateCount) {
                        bg.getStateDrawable(i)?.let { makeTransparent(it) }
                    }
                }
                is android.graphics.drawable.LayerDrawable -> {
                    for (i in 0 until bg.numberOfLayers) {
                        bg.getDrawable(i)?.let { makeTransparent(it) }
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun restoreTransparent(bg: android.graphics.drawable.Drawable?) {
        if (bg == null) return
        try {
            bg.mutate().clearColorFilter()
            when (bg) {
                is android.graphics.drawable.StateListDrawable -> {
                    for (i in 0 until bg.stateCount) {
                        restoreTransparent(bg.getStateDrawable(i))
                    }
                }
                is android.graphics.drawable.LayerDrawable -> {
                    for (i in 0 until bg.numberOfLayers) {
                        restoreTransparent(bg.getDrawable(i))
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    // 短信聊天通道：会话详情页（单/多收件人、RCS 机器人、拦截会话）与新建短信页。
    internal val MMS_CHAT_ACTIVITIES = arrayOf(
        "com.android.mms.ui.activity.phone.activity.SingleRecipientConversationActivity",
        "com.android.mms.ui.activity.phone.activity.MultipleRecipientsConversationActivityPhone",
        "com.android.mms.ui.activity.phone.activity.RcsChatbotConversationActivityPhone",
        "com.android.mms.ui.activity.phone.activity.NewMessageActivity",
        "com.android.mms.ui.BlockedConversationActivity",
    )

    internal fun isSettingsHomeHost(context: android.content.Context): Boolean =
        findActivity(context)?.javaClass?.name == "com.android.settings.MiuiSettings"

    // Match before inflation finishes, even when the wallpaper session isn't ready yet.
    internal fun preserveMmsChat(context: Context): Boolean {
        if (HookRuntime.targetPackage != BackgroundContract.PACKAGE_MMS) return false
        val owner = findActivity(context) ?: return true
        return owner.javaClass.name in MMS_CHAT_ACTIVITIES
    }

    private fun findActivity(ctx: android.content.Context?): Activity? {
        var c = ctx
        var depth = 0
        while (c is android.content.ContextWrapper && depth < 10) {
            if (c is Activity) return c
            c = c.baseContext
            depth++
        }
        return null
    }

    private fun isDescendant(child: View, ancestor: View): Boolean {
        var v: View? = child
        while (v != null) {
            if (v === ancestor) return true
            v = v.parent as? View
        }
        return false
    }

    // 联系人详情页（SubActivity / PeopleDetailActivity）的头像虚化底、滚动容器、内容容器，
    // 其背景往往是头像虚化或主题色而非中性色，通用中性底扫描清不掉；按 id 定位后强制置透明，
    // 首次记录原始背景供适配关闭时还原。
    private fun clearContactsDetailSurface(activity: Activity, name: String) {
        val id = activity.resources.getIdentifier(name, "id", activity.packageName)
        if (id == 0) return
        val view = activity.findViewById<View>(id) ?: return
        val bg = view.background
        if (bg == null) return
        val saved = view.getAdditionalInstanceField(CONTACTS_BG_SAVED + "_" + name)
        if (saved == null) view.setAdditionalInstanceField(CONTACTS_BG_SAVED + "_" + name, bg)
        view.background = ColorDrawable(Color.TRANSPARENT)
    }

    // 缓存联系人进程内 drawable 采样色，避免同一次扫描内对同一 ConstantState 反复创建 8x8 bitmap。
    private val contactsSampledColors = IdentityHashMap<Drawable.ConstantState, Int>()

    // 背景采样为完全不透明（alpha=255）且中性（R≈G≈B，无明显色相）：黑 / 白 / 灰。
    // ColorDrawable 直接读色；其它（GradientDrawable/StateListDrawable/LayerDrawable/9-patch）
    // 渲染 COPY 到 8x8 bitmap 采其合成色，绝不改动原 drawable。
    private fun isOpaqueNeutralSurface(bg: Drawable?): Boolean {
        if (bg == null) return false
        val color: Int
        if (bg is ColorDrawable) {
            color = bg.color
        } else {
            val state = bg.constantState
            val cached = if (state == null) null else contactsSampledColors[state]
            if (cached != null) {
                color = cached
            } else {
                try {
                    if (state == null) return false
                    val copy = state.newDrawable().mutate()
                    val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    copy.setBounds(0, 0, 8, 8)
                    copy.draw(canvas)
                    color = bmp.getPixel(4, 4)
                    bmp.recycle()
                    contactsSampledColors[state] = color
                } catch (_: Throwable) {
                    return false
                }
            }
        }
        if (Color.alpha(color) != 255) return false
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        return maxOf(r, maxOf(g, b)) - minOf(r, minOf(g, b)) <= 24
    }

    // 拨号盘键盘是点击后异步 inflate 的，Activity 生命周期回调抓不到它出现的那一刻；需要在其出现后
    // 补设 alpha / 清一次列表底。列表项随 RecyclerView 回收重绑会恢复不透明底色，必须在绘制前清除
    // 否则会闪白块；但每帧遍历整棵树又会卡。
    //
    // 双监听器配合：
    //   OnGlobalLayoutListener：布局变化时只设一个 dirty 标记（极轻量，带 16ms 节流防抖）。
    //   OnPreDrawListener：每帧只检查 dirty 标记，为 true 才真正遍历清除，并在绘制前一帧生效
    //   （无闪烁），随后重置标记——没有布局变化时每帧只做一次 boolean 判断，几乎零开销。
    private fun installContactsSurfaceRescan(activity: Activity) {
        try {
            if (activity.getAdditionalInstanceField(CONTACTS_RESCAN) == true) return
            val decor = activity.window?.decorView
            if (decor !is ViewGroup) return
            val observer = decor.viewTreeObserver
            if (!observer.isAlive) return

            val globalLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
                if (activity.isFinishing || activity.isDestroyed) return@OnGlobalLayoutListener
                val now = SystemClock.uptimeMillis()
                val last = activity.getAdditionalInstanceField(CONTACTS_ADAPT_AT) as? Long ?: 0L
                if (now - last >= 16L) {
                    activity.setAdditionalInstanceField(CONTACTS_ADAPT_AT, now)
                    activity.setAdditionalInstanceField(CONTACTS_ADAPT_DIRTY, true)
                }
            }
            val preDrawListener = ViewTreeObserver.OnPreDrawListener {
                if (activity.isFinishing || activity.isDestroyed) return@OnPreDrawListener true
                val dirty = activity.getAdditionalInstanceField(CONTACTS_ADAPT_DIRTY) == true
                if (dirty) {
                    activity.setAdditionalInstanceField(CONTACTS_ADAPT_DIRTY, false)
                    adaptContactsSurfaces(activity, false)
                }
                true
            }
            observer.addOnGlobalLayoutListener(globalLayoutListener)
            observer.addOnPreDrawListener(preDrawListener)
            // 用数组保存两个监听器引用，便于销毁时一并摘除。
            activity.setAdditionalInstanceField(CONTACTS_RESCAN, arrayOf(globalLayoutListener, preDrawListener))
        } catch (error: Throwable) {
            log("installContactsSurfaceRescan", error)
        }
    }

    private fun removeContactsSurfaceRescan(activity: Activity) {
        try {
            val saved = activity.getAdditionalInstanceField(CONTACTS_RESCAN)
            if (saved !is Array<*>) return
            val decor = activity.window?.decorView
            if (decor != null) {
                val observer = decor.viewTreeObserver
                if (observer.isAlive) {
                    saved.forEach {
                        when (it) {
                            is ViewTreeObserver.OnGlobalLayoutListener -> observer.removeOnGlobalLayoutListener(it)
                            is ViewTreeObserver.OnPreDrawListener -> observer.removeOnPreDrawListener(it)
                        }
                    }
                }
            }
            activity.setAdditionalInstanceField(CONTACTS_RESCAN, null)
            activity.setAdditionalInstanceField(CONTACTS_ADAPT_DIRTY, null)
        } catch (_: Throwable) {
        }
    }

    private fun resolveId(activity: Activity, name: String): Int {
        return try {
            activity.resources.getIdentifier(name, "id", activity.packageName)
        } catch (_: Throwable) {
            0
        }
    }

    fun stopContacts(activity: Activity?) {
        stopLayer(activity, CONTACTS_SESSION)
    }

    fun destroyContacts(activity: Activity?) {
        removeContacts(activity)
    }

    // 短信（com.android.mms）两条背景通道：
    // 主页 MMS：会话列表、验证码/推广分类列表、短信内部各设置页共用；
    // 聊天 MMS_CHAT：会话详情页（单/多收件人、RCS 机器人、拦截会话）与新建短信页独立。
    fun applyMmsHome(activity: Activity?) {
        if (activity == null) return
        removeMmsChat(activity)
        applyLayer(activity, BackgroundContract.MMS, MMS_SESSION, false)
        if (isMmsListActivity(activity.javaClass.name)) {
            adaptMmsListSurfaces(activity, false)
            installMmsSurfaceRescan(activity)
        }
    }

    fun applyMmsChat(activity: Activity?) {
        if (activity == null) return
        removeMmsHome(activity)
        // 聊天页未单独设置背景时跟随短信主页图（主页也无图则 applyLayer 不渲染）。
        val slot = if (BackgroundContract.query(activity, BackgroundContract.MMS_CHAT).exists) {
            BackgroundContract.MMS_CHAT
        } else {
            BackgroundContract.MMS
        }
        val exists = BackgroundContract.query(activity, slot).exists
        val diagnostic = "slot=$slot exists=$exists"
        if (activity.getAdditionalInstanceField(MMS_CHAT_SOURCE_DIAG) != diagnostic) {
            activity.setAdditionalInstanceField(MMS_CHAT_SOURCE_DIAG, diagnostic)
            HookRuntime.log("[HyperBackground] MMS18 chat $diagnostic")
        }
        applyLayer(activity, slot, MMS_CHAT_SESSION, false)
    }

    // 列表类主页：列表项 selector 是纯白实底，需要中性色递归清除 + 重扫监听。
    private fun isMmsListActivity(className: String?) = className in MMS_LIST_ACTIVITIES

    private val MMS_LIST_ACTIVITIES = hashSetOf(
        "com.android.mms.ui.MmsTabActivity",
        // 验证码/推广/通知分类列表（y2 Fragment 宿主），列表项同为白底 ConversationListItem。
        "com.android.mms.ui.FlatMessageListActivity",
    )

    // 会话列表页：ConversationListItem 的 selector 底是纯白实底（miuix_appcompat_white），
    // 复用联系人的不透明中性色递归清除方案（colorFilter 透明，不替换 background 保留 selector/padding），
    // 但跳过 FAB 子树。仅作用于列表页；聊天页绝不走这里——收件气泡本身就是中性白（#ffffff/#f2f2f2）。
    private fun adaptMmsListSurfaces(activity: Activity, throttled: Boolean) {
        try {
            if (throttled) {
                val last = activity.getAdditionalInstanceField(MMS_ADAPT_AT) as? Long
                val now = SystemClock.uptimeMillis()
                if (last != null && now - last < 200L) return
                activity.setAdditionalInstanceField(MMS_ADAPT_AT, now)
            }
            contactsSampledColors.clear()
            val content = activity.findViewById<View>(android.R.id.content) ?: return
            val fabId = resolveId(activity, "fab")
            val fab = if (fabId == 0) null else activity.findViewById<View>(fabId)
            adaptContactsOpaqueSurfaces(content, true, content, fab)
        } catch (error: Throwable) {
            log("adaptMmsListSurfaces", error)
        }
    }

    // 与 installContactsSurfaceRescan 同构：OnGlobalLayout 只打 dirty 标，OnPreDraw 为 true
    // 才真正遍历清除（绘制前一帧生效，无闪白），无布局变化时每帧只有一次 boolean 判断。
    private fun installMmsSurfaceRescan(activity: Activity) {
        try {
            if (activity.getAdditionalInstanceField(MMS_RESCAN) == true) return
            val decor = activity.window?.decorView
            if (decor !is ViewGroup) return
            val observer = decor.viewTreeObserver
            if (!observer.isAlive) return

            val globalLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
                if (activity.isFinishing || activity.isDestroyed) return@OnGlobalLayoutListener
                val now = SystemClock.uptimeMillis()
                val last = activity.getAdditionalInstanceField(MMS_ADAPT_AT) as? Long ?: 0L
                if (now - last >= 16L) {
                    activity.setAdditionalInstanceField(MMS_ADAPT_AT, now)
                    activity.setAdditionalInstanceField(MMS_ADAPT_DIRTY, true)
                }
            }
            val preDrawListener = ViewTreeObserver.OnPreDrawListener {
                if (activity.isFinishing || activity.isDestroyed) return@OnPreDrawListener true
                if (activity.getAdditionalInstanceField(MMS_ADAPT_DIRTY) == true) {
                    activity.setAdditionalInstanceField(MMS_ADAPT_DIRTY, false)
                    adaptMmsListSurfaces(activity, false)
                }
                true
            }
            observer.addOnGlobalLayoutListener(globalLayoutListener)
            observer.addOnPreDrawListener(preDrawListener)
            activity.setAdditionalInstanceField(MMS_RESCAN, arrayOf(globalLayoutListener, preDrawListener))
        } catch (error: Throwable) {
            log("installMmsSurfaceRescan", error)
        }
    }

    private fun removeMmsSurfaceRescan(activity: Activity) {
        try {
            val saved = activity.getAdditionalInstanceField(MMS_RESCAN)
            if (saved !is Array<*>) return
            val decor = activity.window?.decorView
            if (decor != null) {
                val observer = decor.viewTreeObserver
                if (observer.isAlive) {
                    saved.forEach {
                        when (it) {
                            is ViewTreeObserver.OnGlobalLayoutListener -> observer.removeOnGlobalLayoutListener(it)
                            is ViewTreeObserver.OnPreDrawListener -> observer.removeOnPreDrawListener(it)
                        }
                    }
                }
            }
            activity.setAdditionalInstanceField(MMS_RESCAN, null)
            activity.setAdditionalInstanceField(MMS_ADAPT_DIRTY, null)
        } catch (_: Throwable) {
        }
    }

    fun stopMmsHome(activity: Activity?) {
        stopLayer(activity, MMS_SESSION)
    }

    fun stopMmsChat(activity: Activity?) {
        (activity?.getAdditionalInstanceField(MMS_CHAT_SESSION) as? LayerSession)
            ?.pauseMmsChatRescan()
        stopLayer(activity, MMS_CHAT_SESSION)
    }

    fun destroyMmsHome(activity: Activity?) {
        removeMmsHome(activity)
    }

    fun destroyMmsChat(activity: Activity?) {
        removeMmsChat(activity)
    }

    private fun removeMmsHome(activity: Activity?) {
        if (activity == null) return
        try {
            removeMmsSurfaceRescan(activity)
            val old = activity.getAdditionalInstanceField(MMS_SESSION) as? LayerSession
            if (old != null) removeLayer(activity, MMS_SESSION, old)
        } catch (error: Throwable) {
            log("removeMmsHome", error)
        }
    }

    private fun removeMmsChat(activity: Activity?) {
        if (activity == null) return
        try {
            val old = activity.getAdditionalInstanceField(MMS_CHAT_SESSION) as? LayerSession
            if (old != null) removeLayer(activity, MMS_CHAT_SESSION, old)
        } catch (error: Throwable) {
            log("removeMmsChat", error)
        }
    }

    // View.setBackground hook 回调（短信进程）：列表项随 RecyclerView 回收重绑会恢复 selector
    // 纯白底，在 setBackground 后立即清除，避免等绘制前扫描的延迟白块。
    fun onMmsViewBackgroundChanged(view: View?) {
        if (view == null) return
        try {
            val activity = findActivity(view.context) ?: return
            val chat = activity.getAdditionalInstanceField(MMS_CHAT_SESSION) as? LayerSession
            if (chat != null) {
                chat.clearMmsChatBackground(view)
                return
            }
            if (!isMmsListActivity(activity.javaClass.name)) return
            val content = activity.findViewById<View>(android.R.id.content) ?: return
            if (!isDescendant(view, content) || isTransientPopup(view)) return
            val bg = view.background
            if (bg != null && isOpaqueNeutralSurface(bg)) {
                makeTransparent(bg)
                view.invalidate()
            }
        } catch (_: Throwable) {
        }
    }

    private fun isTransientPopup(view: View): Boolean {
        // PopupWindow and Dialog have their own window, but can share the Activity Context.
        // Some MIUIX panels are hosted in the Activity window instead; exclude those too.
        var node: View? = view
        while (node != null) {
            val type = node.javaClass.name
            if (type == "miuix.appcompat.internal.widget.DialogParentPanel2" ||
                type == "miuix.popupwidget.widget.PopupView" ||
                type == "android.widget.PopupWindow\$PopupDecorView" ||
                (type == "miuix.smooth.SmoothFrameLayout2" && isMmsListPopup(node))
            ) return true
            node = node.parent as? View
        }
        return false
    }

    private fun isMmsListPopup(frame: View): Boolean {
        val group = frame as? ViewGroup ?: return false
        for (i in 0 until group.childCount) {
            val spring = group.getChildAt(i) as? ViewGroup ?: continue
            if (spring.javaClass.name != "miuix.springback.view.SpringBackLayout") continue
            for (j in 0 until spring.childCount) {
                if (spring.getChildAt(j) is android.widget.ListView) return true
            }
        }
        return false
    }

    private fun removeContacts(activity: Activity?) {
        if (activity == null) return
        try {
            removeContactsSurfaceRescan(activity)
            val old = activity.getAdditionalInstanceField(CONTACTS_SESSION) as? LayerSession
            if (old != null) removeLayer(activity, CONTACTS_SESSION, old)
        } catch (error: Throwable) {
            log("removeContacts", error)
        }
    }

    fun enterDevice(activity: Activity?) {
        if (activity == null) return
        activity.setAdditionalInstanceField(DEVICE_ACTIVE, true)
        removeGlobal(activity)
    }

    fun leaveDevice(activity: Activity?) {
        if (activity == null) return
        activity.removeAdditionalInstanceField(DEVICE_ACTIVE)
        try {
            val decor = activity.window?.decorView
            if (decor != null && !activity.isFinishing) decor.post { applyGlobal(activity) }
        } catch (_: Throwable) {
        }
    }

    /**
     * Secondary settings pages need a stable readability surface when the wallpaper is visible.
     * The launcher home itself is deliberately excluded. This runs only below the page content,
     * so native controls remain clickable and their accent colors are preserved.
     */
    /**
     * True for My Device pages. Those pages own a separate background/card channel, and the
     * secondary-page glass must never restyle their MiuiVersionCard overlay. DEVICE_ACTIVE is
     * only set when the fragment resumes, so the page ids are checked as well (the posted
     * applyGlobal runnable can run before the fragment's onResume).
     */
    internal fun isDevicePageActivity(activity: Activity?): Boolean {
        if (activity == null) return false
        if (activity.getAdditionalInstanceField(DEVICE_ACTIVE) == true) return true
        if (activity.packageName != BackgroundContract.PACKAGE_SETTINGS) return false
        // The launcher Activity of Settings never hosts the device detail layout.
        // Keep the explicit fragment flag above, and probe only ambiguous hosts.
        if (activity.javaClass.name == "com.android.settings.MiuiSettings") return false
        return runCatching {
            val id = activity.resources.getIdentifier("device_basic_layout", "id", activity.packageName)
            id != 0 && activity.findViewById<View>(id) != null
        }.getOrDefault(false)
    }

    /** 应用设置 (AppManager) keeps the wallpaper fully visible: no readability glass there. */
    internal fun isWallpaperPassthroughPage(activity: Activity?): Boolean =
        activity?.javaClass?.name == "com.miui.appmanager.AppManagerMainActivity"

    private fun usesSecondaryReadability(activity: Activity, home: Boolean): Boolean {
        if (!settingsMenuGlassEnabledFor(activity.packageName)) return false
        // The device-information fragment owns a separate background channel. It can be
        // hosted by the same SubSettings Activity as ordinary secondary pages, so the
        // activity class alone is not a safe discriminator. Never attach the secondary
        // scrim/card pass while that channel is active.
        if (isDevicePageActivity(activity)) return false
        // The Settings home is the entry surface for every option. It keeps the
        // existing wallpaper channel, but needs the same light/dark readability
        // layer as the secondary pages. Device information uses its own channel
        // and is intentionally left out here.
        if (home) {
            return activity.packageName == BackgroundContract.PACKAGE_SETTINGS &&
                activity.javaClass.name == "com.android.settings.MiuiSettings"
        }
        if (isSearchPreferences(activity)) return settingsMenuGlassEnabled()
        if (BackgroundContract.isSharedSettingsHost(activity.packageName)) {
            return settingsMenuGlassEnabled() && sharedSettingsPage(activity.packageName, activity.javaClass.name)
        }
        return when (activity.packageName) {
            BackgroundContract.PACKAGE_SETTINGS,
            BackgroundContract.PACKAGE_PHONE,
            BackgroundContract.PACKAGE_GREENGUARD,
            BackgroundContract.PACKAGE_BUGREPORT,
            BackgroundContract.PACKAGE_SECURITY_CENTER,
            BackgroundContract.PACKAGE_SECURITY_CENTER_POWER,
            BackgroundContract.PACKAGE_POWER_KEEPER,
            BackgroundContract.PACKAGE_MI_SETTINGS -> true
            BackgroundContract.PACKAGE_HOME -> {
                val name = activity.javaClass.name.lowercase()
                // Never change the desktop launcher home. Only launcher settings activities qualify.
                name.contains("setting") || name.contains("desktop") || name.contains("gesture")
            }
            else -> false
        }
    }

    /**
     * Give list popups (Spinner drop-downs such as 省电与电池 → 当前模式) a readable rounded
     * card. Their default surface is translucent and lets the page text below show through.
     */
    internal fun applyReadablePopup(content: View) {
        if (!settingsMenuGlassEnabledFor(HookRuntime.targetPackage)) return
        val group = content as? ViewGroup ?: return
        // The window content is an outer frame around the real MIUIX panel; painting the
        // outer frame leaves the native translucent inner panel visible inside it (double
        // rounded frame). Style the inner child that owns the list instead.
        val panel = listPanelOf(group) ?: return
        val night = (panel.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val density = panel.resources.displayMetrics.density
        val fill = if (night) Color.argb(0xE8, 26, 27, 31) else Color.argb(0xE8, 240, 241, 244)
        panel.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(fill)
            cornerRadius = 22f * density
            setStroke(
                density.toInt().coerceAtLeast(1),
                if (night) Color.argb(0x36, 255, 255, 255) else Color.argb(0x24, 0, 0, 0),
            )
        }
        panel.clipToOutline = true
        panel.outlineProvider = ViewOutlineProvider.BACKGROUND
    }

    /** Direct child of the popup window content that contains the list (the MIUIX panel). */
    private fun listPanelOf(content: ViewGroup): View? {
        for (index in 0 until content.childCount) {
            val child = content.getChildAt(index)
            if (containsListView(child)) return child
        }
        return if (containsListView(content)) content else null
    }

    private fun containsListView(view: View): Boolean {
        if (view is android.widget.ListView) return true
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                if (containsListView(view.getChildAt(index))) return true
            }
        }
        return false
    }

    /** Used by the card router to scope forced secondary glass to the current Activity. */
    internal fun isSecondaryReadabilityContext(context: Context?): Boolean {
        var current = context
        repeat(8) {
            if (current is Activity) {
                return current.getAdditionalInstanceField(SECONDARY_READABILITY_ACTIVE) == true
            }
            val wrapper = current as? android.content.ContextWrapper ?: return false
            val base = wrapper.baseContext
            if (base === current) return false
            current = base
        }
        return false
    }

    /** A SIM selection can change without a layout. Reuse the existing background event. */
    internal fun onSimBackgroundBound(view: View) {
        val activity = findActivity(view.context) ?: return
        if (activity.javaClass.name != "com.android.phone.settings.MobileNetworkSettings") return
        val session = activity.getAdditionalInstanceField(GLOBAL_SESSION) as? LayerSession ?: return
        session.tintSimSelection(view)
    }

    private fun isSearchPreferences(activity: Activity): Boolean =
        activity.javaClass.name == "com.android.quicksearchbox.preferences.SearchSettingsPreferenceActivity" &&
            activity.packageName == "com.android.quicksearchbox"

    private fun sharedSettingsPage(pkg: String, name: String): Boolean = when (pkg) {
        BackgroundContract.PACKAGE_MILINK ->
            name == "com.miui.circulate.world.ui.connectivitysettings.ConnectivityActivity" ||
                name == "com.milink.ui.setting.SettingActivity"
        BackgroundContract.PACKAGE_THEME_MANAGER ->
            name == "com.android.thememanager.settings.personalize.activity.PersonalizeActivity"
        else -> false
    }

    /** A null result is the only path that may attach a global wallpaper. Reasons use fixed codes. */
    private fun globalSkipReason(activity: Activity): String? {
        val pkg = activity.packageName
        val name = activity.javaClass.name
        if (pkg == BackgroundContract.PACKAGE_SETTINGS && name == "com.android.settings.MiuiSettings")
            return "HOME_CHANNEL"
        if (isSensitiveTransientActivity(name) || isSensitiveTransientWindow(activity)) return "TRANSIENT"
        wallpaperBlockReason(pkg)?.let { return it }
        if ((sharedSettingsPage(pkg, name) || isSearchPreferences(activity)) &&
            !settingsMenuGlassEnabled()) return "GLASS_OFF"

        // Keep the existing per-host page filters. The contacts and SMS channels own their surfaces.
        val allowed = when (pkg) {
            BackgroundContract.PACKAGE_SETTINGS ->
                return if (activity.getAdditionalInstanceField(DEVICE_ACTIVE) == true) "DEVICE_PAGE" else null
            BackgroundContract.PACKAGE_MILINK -> name.contains(".ui.connectivitysettings.") ||
                name == "com.milink.ui.setting.SettingActivity" || name.endsWith(".NetWorkingActivity")
            BackgroundContract.PACKAGE_PHONE -> matchesPhoneSettings(name)
            BackgroundContract.PACKAGE_ACCOUNT -> matchesAccountSettings(name)
            BackgroundContract.PACKAGE_THEME_MANAGER -> matchesThemeSettings(name)
            BackgroundContract.PACKAGE_HOME -> matchesHomeSettings(name)
            BackgroundContract.PACKAGE_SECURITY_CENTER -> matchesSecurityCenterSettings(name)
            BackgroundContract.PACKAGE_SECURITY_CENTER_POWER, BackgroundContract.PACKAGE_POWER_KEEPER -> true
            BackgroundContract.PACKAGE_MI_SETTINGS -> matchesMiSettings(name)
            BackgroundContract.PACKAGE_CONTACTS, BackgroundContract.PACKAGE_MMS -> return "DEDICATED_CHANNEL"
            else -> isGenericFullScreenPage(activity)
        }
        return if (allowed) null else "PAGE_FILTER"
    }

    /**
     * 通用页面判定：与 dynamic 的 CardSurfaceDetector 同源——不看包名、不看资源 id，
     * 只看窗口结构本身。这里判的是「当前 Activity 是不是一个全屏、已承载内容的大页面」：
     *
     *  1. 窗口必须是不透明的全屏窗口（宽高均为 MATCH_PARENT）。浮窗、半透明、对话框形态
     *     （权限 / 支付 / 登录 / 凭据 / 选择器）在 [isSensitiveTransientWindow] 里已排除，
     *     这里再兜一次，保证本判定自成闭环、可独立复用。
     *  2. 内容层 android.R.id.content 存在，且至少有一个可见子视图——空窗口、纯骨架、
     *     无内容的中转 Activity 不挂。
     *
     * 刻意不卡「内容量出来多大」：onContentChanged 时尺寸还是 0，卡尺寸会让首帧挂不上、
     * 退化成 post 异步补挂，于是先绘制原生底色再补背景、闪一下。宁可让空页面也挂上背景
     * （随后 inflate 的内容会盖住它，无副作用），也不牺牲首帧无闪。
     */
    private fun isGenericFullScreenPage(activity: Activity?): Boolean {
        if (activity == null) return false
        try {
            val lp = activity.window?.attributes ?: return false
            if (lp.width != WindowManager.LayoutParams.MATCH_PARENT
                || lp.height != WindowManager.LayoutParams.MATCH_PARENT
            ) {
                return false
            }
        } catch (_: Throwable) {
            return false
        }
        val content = activity.findViewById<View>(android.R.id.content) as? ViewGroup ?: return false
        for (i in 0 until content.childCount) {
            if (content.getChildAt(i).visibility == View.VISIBLE) return true
        }
        return false
    }

    private fun isSensitiveTransientWindow(activity: Activity?): Boolean {
        if (activity == null) return false
        var a: TypedArray? = null
        try {
            val attrs = intArrayOf(android.R.attr.windowIsTranslucent, android.R.attr.windowIsFloating)
            a = activity.obtainStyledAttributes(attrs)
            if (a.getBoolean(0, false) || a.getBoolean(1, false)) return true
        } catch (_: Throwable) {
        } finally {
            try {
                a?.recycle()
            } catch (_: Throwable) {
            }
        }
        try {
            val w: Window? = activity.window
            if (w != null) {
                val lp = w.attributes
                if (lp != null && (lp.width != WindowManager.LayoutParams.MATCH_PARENT
                        || lp.height != WindowManager.LayoutParams.MATCH_PARENT)
                    && lp.width > 0 && lp.height > 0
                ) return true
            }
        } catch (_: Throwable) {
        }
        return false
    }

    private fun isSensitiveTransientActivity(className: String?): Boolean {
        if (className == null) return false
        val n = className.lowercase()
        return n.contains("permissionactivity")
            || n.contains("requirepermission")
            || n.contains("permissiondialog")
            || n.contains("authorization")
            || n.contains("authorize")
            || n.contains("accesscheckactivity")
            || n.contains("confirmcredential")
            || n.contains("credential")
            || n.contains("password")
            || n.contains("pinactivity")
            || n.contains("payment")
            || n.contains("wallet")
            || n.contains("login")
            || n.contains("signin")
            || n.contains("oauth")
            || n.contains("passport")
            || n.contains("emergency")
            || n.contains("dialer")
            || n.contains("incall")
            || n.contains("confirmdialog")
            || n.contains("grant")
            || n.endsWith("ctaactivity")
            || n.contains("transparentactivity")
            || n.contains("dialogactivity")
    }

    private fun matchesPhoneSettings(className: String?): Boolean {
        val n = className?.lowercase() ?: ""
        return n.startsWith("com.android.phone.settings.")
            || n.contains("setting")
            || n.contains("calloptions")
            || n.contains("callbarringoptions")
            || n.contains("callfeaturessetting")
            || n.contains("callforwardtype")
            || n.contains("callforwardoptions")
            || n.contains("additionalcalloptions")
            || n.endsWith("fivegnrcasettingactivity")
            || n.endsWith("nrdisplayactivity")
    }

    private fun matchesAccountSettings(className: String?): Boolean {
        val n = className?.lowercase() ?: ""
        return n.contains(".settings.")
            || n.contains("accountsettings")
            || n.contains("accountsecurity")
            || n.contains("agreementandprivacy")
            || n.contains("systemadactivity")
            || n.contains("userdetailinfo")
            || n.contains("userphoneinfo")
            || n.contains("devicesettinglist")
            || n.contains("devicedetailinfo")
            || n.contains("snslistactivity")
            || n.contains("snsaccountactivity")
    }

    private fun matchesThemeSettings(className: String?): Boolean {
        val n = className?.lowercase() ?: ""
        return n.contains(".settings.")
            || n.contains("themesettings")
            || n.contains("themepreference")
            || n.contains("themeabout")
            || n.endsWith(".activity.themetabactivity")
            || n.contains("themeandwallpaper")
            || n.contains("wallpapersettings")
            || n.contains("wallpapersubsetting")
            || n.contains("wallpapertabactivity")
            || n.contains("wallpapermiuitab")
            || n.contains("privacysettings")
            || n.contains("authoritymanagement")
            || n.contains("supportthemeactivity")
            || n.contains("personalize")
            || n.contains("aifromsettings")
    }

    private fun matchesHomeSettings(className: String?): Boolean {
        val n = className?.lowercase() ?: ""
        return n.contains(".settings.")
            || n.contains("settingsactivity")
            || n.contains("homesettings")
            || n.contains("launchersettings")
    }

    private fun matchesSecurityCenterSettings(className: String?): Boolean {
        val n = className?.lowercase() ?: ""
        return n.contains(".settings.")
            || n.contains("setting")
            || n.contains("power")
            || n.contains("battery")
            || n.contains("autostart")
            || n.contains("appmanager")
            || n.contains("privacy")
            || n.contains("permission")
            || n.contains("networkassistant")
            || n.contains("garbage")
        // 优化加速（optimiz）有内存圆环、应用列表等自定义视觉，不注入全局背景。
    }

    private fun matchesMiSettings(className: String?): Boolean {
        val n = className?.lowercase() ?: ""
        return n.contains("healthy")
            || n.contains("usagestat")
            || n.contains("focusmode")
            || n.contains("devicelimit")
            || n.contains("appusage")
            || n.contains("screen")
            || n.contains("settings")
    }

    // 通讯录主界面（PeopleActivity）、联系人详情页（SubActivity 承载 ContactDetailAtyFragment /
    // PeopleDetailAtyFragment）以及 PeopleDetailActivity 共用同一 contacts 背景通道；
    // 来电、快速联系卡、权限弹窗等其它页面不在此列。
    private fun matchesContactsSettings(className: String?): Boolean {
        if (className == null) return false
        return className == "com.android.contacts.activities.PeopleActivity" ||
            className == "com.android.contacts.activities.SubActivity" ||
            className == "com.android.contacts.activities.PeopleDetailActivity"
    }

    private fun removeGlobal(activity: Activity?) {
        if (activity == null) return
        try {
            val old = activity.getAdditionalInstanceField(GLOBAL_SESSION) as? LayerSession
            if (old != null) removeLayer(activity, GLOBAL_SESSION, old)
        } catch (error: Throwable) {
            log("removeGlobal", error)
        }
    }

    private fun applyLayer(activity: Activity, slot: String, fieldKey: String, home: Boolean) {
        try {
            val source = BackgroundContract.query(activity, slot)
            val old = activity.getAdditionalInstanceField(fieldKey) as? LayerSession
            if (!source.exists) {
                if (BackgroundContract.GLOBAL == slot) {
                    diagnostic(activity, "source-missing remote-file=" + BackgroundContract.remoteMediaName(slot))
                }
                if (old != null) removeLayer(activity, fieldKey, old)
                return
            }

            val contentView = activity.findViewById<View>(android.R.id.content)
            if (contentView !is ViewGroup) return
            val content: ViewGroup = contentView
            val host = selectLayerHost(activity, content, home)
            val transparentTopBar = host !== content

            // Keep the media in android.R.id.content. This is the path already verified on
            // device interconnection. Miuix secondary pages are the one deliberate exception:
            // their expanded action bar is a sibling of android.R.id.content, so the media must
            // sit one level higher in the known ActionBarOverlayLayout to continue behind the
            // status bar, back button and large title. We never promote to DecorView.
            if (old != null && !old.media.loadFailed && old.media.sourceKey() == source.cacheKey()
                && old.media.parent === host && (old.observedRoot === host || !old.media.isReady)
            ) {
                old.media.onHostResume()
                // onReady owns the first pass. Before attach the session has no host or homeMode.
                if (home && !old.media.isReady) return
                old.refresh(activity, home)
                old.applySecondaryReadability(activity, host, usesSecondaryReadability(activity, home))
                return
            }
            if (old != null) removeLayer(activity, fieldKey, old)
            val originalRoot = if (content.childCount > 0) content.getChildAt(0) else null
            val media = BackgroundMediaView(activity, source)
            val mediaParams: ViewGroup.LayoutParams = if (host is FrameLayout)
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            else
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

            val session = LayerSession(media)
            host.addView(media, 0, mediaParams)
            activity.setAdditionalInstanceField(fieldKey, session)
            media.onReady = ready@{
                if (!activity.isDestroyed && media.parent === host) {
                    if (host !== content) session.clear(host)
                    session.clear(content)
                    if (originalRoot != null) session.clear(originalRoot)
                    // The MMS-specific path already clears the list ancestors. A generic
                    // content ID can resolve to a child of a smart message instead.
                    if (fieldKey == MMS_CHAT_SESSION) {
                        session.attach(activity, host, home, transparentTopBar)
                        return@ready
                    }
                    clearNamed(activity, session, "nestedheaderlayout")
                    clearNamed(activity, session, "nested_header_layout")
                    clearNamed(activity, session, "scroll_headers")
                    clearNamed(activity, session, "main_content")
                    if (!home) {
                        clearNamed(activity, session, "prefs_container")
                        clearNamed(activity, session, "preference_recyclerview")
                        clearNamed(activity, session, "recycler_view")
                        clearNamed(activity, session, "content")
                        clearNamed(activity, session, "content_view")
                        clearNamed(activity, session, "content_wrapper")
                        clearNamed(activity, session, "action_bar_activity_content")
                        clearNamed(activity, session, "area_content")
                        clearNamed(activity, session, "auto_content")
                        // 联系人详情页（PeopleDetailActivity）专用容器：头像模糊底 / 滚动容器 / 内容容器，
                        // 其背景可能是头像虚化或主题色而非中性色，通用中性底扫描清不掉，这里强制透明。
                        clearNamed(activity, session, "container_layout")
                        clearNamed(activity, session, "zoom_scrollview")
                        clearNamed(activity, session, "content_container")
                    }
                    session.attach(activity, host, home, transparentTopBar)
                    session.applySecondaryReadability(
                        activity, host, usesSecondaryReadability(activity, home),
                    )
                }
            }
            if (BackgroundContract.GLOBAL == slot) {
                diagnostic(activity, "applied host=" + host.javaClass.name
                    + " root=" + (if (originalRoot == null) "none" else originalRoot.javaClass.name)
                    + " topBar=" + (if (transparentTopBar) "transparent" else "content-only")
                    + " activity=" + activity.javaClass.name)
            }
        } catch (error: Throwable) {
            log("applyLayer/$slot", error)
        }
    }

    private fun selectLayerHost(activity: Activity?, content: ViewGroup, home: Boolean): ViewGroup {
        // MobileNetworkSettings uses MIUIX ActionBarOverlayLayout for page animation.
        // Keep the custom background outside that animated container so it does not
        // slide together with the page and create a ghost/double-background frame.
        if (activity != null
            && "com.android.phone" == activity.packageName
            && "com.android.phone.settings.MobileNetworkSettings" == activity.javaClass.name
        ) {
            try {
                val windowContent = activity.findViewById<View>(android.R.id.content)
                if (windowContent is ViewGroup) {
                    val windowHost: ViewGroup = windowContent
                    val parent: ViewParent? = windowHost.parent

                    if (parent is ViewGroup
                        && parent.javaClass.name.contains("ActionBarOverlayLayout")
                    ) {
                        return parent
                    }
                    return windowHost
                }
            } catch (error: Throwable) {
                log("selectLayerHost/MobileNetworkSettings", error)
            }
        }

        if (home || activity == null) return content
        try {
            val parent = content.parent
            if (parent is ViewGroup && isMiuixActionBarHost(activity, parent)) {
                return parent
            }

            val id = activity.resources.getIdentifier(
                "action_bar_overlay_layout", "id", activity.packageName)
            val candidate = if (id == 0) null else activity.findViewById<View>(id)
            if (candidate is ViewGroup
                && candidate !== activity.window?.decorView
                && isAncestor(candidate, content)
                && isMiuixActionBarHost(activity, candidate)
            ) {
                return candidate
            }
        } catch (_: Throwable) {
        }
        return content
    }

    private fun isMiuixActionBarHost(activity: Activity?, view: ViewGroup?): Boolean {
        if (view == null) return false
        val cls = view.javaClass.name.lowercase()
        val idName = resourceEntryName(activity, view)
        return cls.contains("miuix.appcompat.internal.app.widget.actionbaroverlaylayout")
            || cls.contains("miuix.appcompat.internal.app.widget.actionbarmovablelayout")
            || "action_bar_overlay_layout" == idName
    }

    private fun isAncestor(ancestor: ViewGroup, child: View?): Boolean {
        var current: View? = child
        while (current != null) {
            if (current === ancestor) return true
            val parent: ViewParent? = current.parent
            current = if (parent is View) parent else null
        }
        return false
    }

    private fun resourceEntryName(activity: Activity?, view: View?): String {
        if (activity == null || view == null || view.id == View.NO_ID || view.id == 0) return ""
        return try {
            activity.resources.getResourceEntryName(view.id).lowercase()
        } catch (_: Throwable) {
            ""
        }
    }

    private fun diagnostic(activity: Activity, message: String) {
        try {
            val previous = activity.getAdditionalInstanceField(GLOBAL_DIAGNOSTIC)
            if (message == previous) return
            activity.setAdditionalInstanceField(GLOBAL_DIAGNOSTIC, message)
            BackgroundContract.reportDiagnostic(activity, message)
        } catch (_: Throwable) {
        }
    }

    private fun stopLayer(activity: Activity?, fieldKey: String) {
        if (activity == null) return
        try {
            val s = activity.getAdditionalInstanceField(fieldKey) as? LayerSession
            if (s != null) s.media.onHostStop()
        } catch (error: Throwable) {
            log("stopLayer", error)
        }
    }

    private fun removeLayer(activity: Activity, fieldKey: String, session: LayerSession) {
        activity.removeAdditionalInstanceField(fieldKey)
        val parent = session.media.parent as? ViewGroup
        if (parent != null) parent.removeView(session.media)
        session.media.dispose()
        session.removeSecondaryReadability()
        session.detach()
        session.restore()
    }

    fun shouldSuppressDeviceShader(fragment: Any?): Boolean {
        val session = fragment?.getAdditionalInstanceField(DEVICE_SESSION) as? DeviceSession ?: return false
        return session.media.hasRenderedFrame && !session.media.loadFailed &&
            session.media.isAttachedToWindow && session.media.parent === session.backgroundView.parent
    }

    fun applyDevice(fragment: Any?) {
        if (fragment == null) return
        try {
            val context = contextFromFragment(fragment) ?: return
            val activity = activityFromFragment(fragment)
            val source = BackgroundContract.query(context, BackgroundContract.DEVICE)
            val old = fragment.getAdditionalInstanceField(DEVICE_SESSION) as? DeviceSession
            val mode = com.ciallo.hyperbackground.appearance.SettingsAppearanceSources.query(context, com.ciallo.hyperbackground.appearance.APPEARANCE_SLOT_DEVICE).deviceBackgroundMode
            if (mode != com.ciallo.hyperbackground.appearance.DEVICE_BG_CUSTOM || !source.exists) {
                if (old != null) removeDevice(fragment, old, true)
                if (activity != null) applyFontMode(activity)
                return
            }
            if (old != null && !old.media.loadFailed && old.media.sourceKey() == source.cacheKey()
                && old.media.parent != null && old.media.parent === old.backgroundView.parent
                && fragment.getObjectField("mBgEffectView") === old.backgroundView
            ) {
                if (old.media.hasRenderedFrame) {
                    old.backgroundView.visibility = View.INVISIBLE
                    stopOriginalShader(fragment, old.backgroundView)
                }
                old.media.onHostResume()
                if (activity != null) applyFontMode(activity)
                return
            }
            val rememberedVisibility = old?.originalVisibility ?: Int.MIN_VALUE
            val field = fragment.getObjectField("mBgEffectView")
            if (field !is View) return
            val backgroundView: View = field
            if (backgroundView.parent !is ViewGroup) return
            val parent = backgroundView.parent as ViewGroup
            val media = BackgroundMediaView(context, source)
            if (old != null) removeDevice(fragment, old, false)
            if (rememberedVisibility != Int.MIN_VALUE) {
                backgroundView.visibility = rememberedVisibility
            }
            var index = parent.indexOfChild(backgroundView)
            if (index < 0) index = 0
            try {
                parent.addView(media, index + 1, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            } catch (e: Throwable) {
                media.dispose()
                backgroundView.visibility =
                    if (rememberedVisibility != Int.MIN_VALUE) rememberedVisibility else View.VISIBLE
                throw e
            }
            val session = DeviceSession(
                backgroundView,
                if (rememberedVisibility != Int.MIN_VALUE) rememberedVisibility else backgroundView.visibility,
                media)
            fragment.setAdditionalInstanceField(DEVICE_SESSION, session)
            media.onFirstFrame = {
                if (fragment.getAdditionalInstanceField(DEVICE_SESSION) === session &&
                    !media.loadFailed && media.parent === parent && backgroundView.parent === parent) {
                    backgroundView.visibility = View.INVISIBLE
                    stopOriginalShader(fragment, backgroundView)
                }
            }
            if (activity != null) applyFontMode(activity)
        } catch (error: Throwable) {
            log("applyDevice", error)
        }
    }

    fun stopDevice(fragment: Any?) {
        if (fragment == null) return
        try {
            val s = fragment.getAdditionalInstanceField(DEVICE_SESSION) as? DeviceSession
            if (s != null) s.media.onHostStop()
        } catch (error: Throwable) {
            log("stopDevice", error)
        }
    }

    fun destroyDevice(fragment: Any?) {
        if (fragment == null) return
        try {
            val session = fragment.removeAdditionalInstanceField(DEVICE_SESSION) as? DeviceSession
            if (session != null) removeDeviceView(session, false)
        } catch (error: Throwable) {
            log("destroyDevice", error)
        }
    }

    fun applyFontMode(activity: Activity?) {
        if (activity == null || preserveMmsChat(activity)) return
        try {
            val mode = HookRuntime.preferences().getInt(BackgroundContract.FONT_MODE, BackgroundContract.FONT_FOLLOW)
            val home = activity.javaClass.name == "com.android.settings.MiuiSettings"
            val follow = mode == BackgroundContract.FONT_FOLLOW
            if (home && follow && activity.getAdditionalInstanceField(HOME_FONT_OVERRIDE) != true) return
            val root = activity.findViewById<View>(android.R.id.content) ?: return
            if (home && !follow) activity.setAdditionalInstanceField(HOME_FONT_OVERRIDE, true)
            applyTextRecursive(root, mode)
            if (home && follow) activity.removeAdditionalInstanceField(HOME_FONT_OVERRIDE)
        } catch (error: Throwable) {
            log("applyFontMode", error)
        }
    }

    private fun applyTextRecursive(view: View?, mode: Int) {
        if (view is TextView) {
            val saved = view.getAdditionalInstanceField(ORIGINAL_TEXT_COLOR)
            if (mode == BackgroundContract.FONT_FOLLOW) {
                if (saved is Int) {
                    view.setTextColor(saved)
                    view.removeAdditionalInstanceField(ORIGINAL_TEXT_COLOR)
                }
            } else {
                if (saved !is Int) view.setAdditionalInstanceField(ORIGINAL_TEXT_COLOR, view.currentTextColor)
                TextColorOverride.apply(view, mode)
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) applyTextRecursive(view.getChildAt(i), mode)
        }
    }

    private fun removeDevice(fragment: Any, session: DeviceSession, restoreBackground: Boolean) {
        fragment.removeAdditionalInstanceField(DEVICE_SESSION)
        removeDeviceView(session, restoreBackground)
    }

    private fun removeDeviceView(session: DeviceSession, restoreBackground: Boolean) {
        val parent = session.media.parent as? ViewGroup
        if (parent != null) parent.removeView(session.media)
        session.media.dispose()
        if (restoreBackground) session.backgroundView.visibility = session.originalVisibility
    }

    private fun stopOriginalShader(fragment: Any?, backgroundView: View) {
        try {
            val controller = fragment?.getObjectField("mBgEffectController")
            if (controller != null) controller.callMethod("stop")
        } catch (_: Throwable) {
        }
        try {
            backgroundView.setRenderEffect(null)
        } catch (_: Throwable) {
        }
    }

    private fun contextFromFragment(fragment: Any?): Context? {
        val context = fragment?.callMethod("getContext")
        if (context is Context) return context
        val activity = fragment?.callMethod("getActivity")
        return if (activity is Context) activity else null
    }

    private fun activityFromFragment(fragment: Any?): Activity? {
        return try {
            fragment?.callMethod("getActivity") as? Activity
        } catch (_: Throwable) {
            null
        }
    }

    private fun clearNamed(activity: Activity, session: LayerSession, name: String) {
        val id = activity.resources.getIdentifier(name, "id", activity.packageName)
        if (id == 0) return
        val view = activity.findViewById<View>(id) ?: return
        session.clear(view)
    }

    private fun log(stage: String, error: Throwable) {
        com.ciallo.hyperbackground.util.log("[HyperBackground] " + stage + " failed: " + error)
        com.ciallo.hyperbackground.util.log(error)
    }

    private class LayerSession(val media: BackgroundMediaView) {
        private companion object {
            const val RESCAN_WINDOW_MS = 2500L
        }

        private val clearedViews = ArrayList<View>()
        private val originalBackgrounds = ArrayList<Drawable>()
        private val clearedImages = ArrayList<ImageView>()
        private val originalImages = ArrayList<Drawable>()
        private val actionBarSurfaces = ArrayList<ActionBarSurface>()
        var observedRoot: ViewGroup? = null
            private set
        private var homeMode = false
        private var transparentTopBar = false
        private var statusBarWindow: Window? = null
        private var originalStatusBarColor = 0
        private var statusBarColorSaved = false
        private var observedActivity: Activity? = null
        private var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
        private var rescanDeadline = 0L
        private var lastRescanAt = 0L
        private val sampledColors = IdentityHashMap<Drawable.ConstantState, Int>()
        // Only the verified MMS 18 conversation containers; never walk message rows.
        private val mmsChatSurfaces = IdentityHashMap<View, Boolean>()
        private var mmsChatReported = false
        private var bubbles: MmsBubbleGlass? = null
        private var editorPanel: View? = null
        private var panelDrawable: Drawable? = null
        private var panelOriginalAlpha = 255

        private var editorGlass: MmsEditorGlass? = null
        private var readabilityOverlay: View? = null
        private val contrastTextViews = ArrayList<TextView>()
        private val contrastOriginalColors = IdentityHashMap<TextView, ColorStateList>()
        private val contrastOriginalHints = IdentityHashMap<TextView, ColorStateList?>()
        private val contrastShadows = IdentityHashMap<TextView, Boolean>()
        private var readabilityListener: ViewTreeObserver.OnGlobalLayoutListener? = null
        private var readabilityDeadline = 0L
        private var powerPreDraw: ViewTreeObserver.OnPreDrawListener? = null
        private var powerPreDrawRoot: View? = null
        private var powerLastCount = -1
        private var powerFirstChild: View? = null
        /** 本层会话里由模块亲手设置到各 View 上的背景实例（玻璃或清底占位），用于零成本判断是否被原生重新绑定覆盖。 */
        private val styleStamps = java.util.IdentityHashMap<View, android.graphics.drawable.Drawable>()
        private var lastReadabilityAt = 0L
        private val glassSurfaceViews = ArrayList<View>()
        private val glassSurfaceOriginals = IdentityHashMap<View, Drawable?>()
        private val glassSurfaceOriginalClips = IdentityHashMap<View, Boolean>()
        private val glassSurfaceOriginalProviders = IdentityHashMap<View, ViewOutlineProvider?>()
        private val secondaryHostViews = ArrayList<View>()
        private val secondaryHostOriginals = IdentityHashMap<View, Drawable?>()
        private var maskedList: ViewGroup? = null
        private fun markSecurityMask(list: ViewGroup, target: View) {
            if (maskedList === list && securityCardMask(list) === target) return
            maskedList?.removeAdditionalInstanceField(SECURITY_MASK)
            list.setAdditionalInstanceField(SECURITY_MASK, java.lang.ref.WeakReference(target))
            maskedList = list
            list.invalidate()
        }
        private var readabilityActive = false
        private var readabilityGeneration = 0
        private var readabilityListenerRoot: View? = null
        private var readabilityPostedRoot: View? = null
        private var readabilityPostedTask: Runnable? = null
        private var searchStamp: HomeSearchStamp? = null
        private var homeNames: HomeResourceNames? = null

        private fun homeEntry(view: View): HomeResourceNames.Entry? {
            val id = view.id
            if (id == View.NO_ID || id == 0) return null
            val names = homeNames ?: HomeResourceNames().also { homeNames = it }
            val resources = view.resources
            return names.lookup(resources, id) {
                runCatching { resources.getResourceEntryName(id) }.getOrNull()
            }
        }
        private var simFills: IdentityHashMap<View, Pair<Drawable, Int>>? = null

        fun tintSimSelection(view: View) {
            if (!readabilityActive || view.javaClass.name != SimSelection.VIEW) return
            val background = view.background
            val previous = simFills?.get(view)
            if (previous != null && previous.first !== background) {
                previous.first.clearColorFilter()
                simFills?.remove(view)
            }
            if (background == null || background.javaClass.name != "miuix.smooth.SmoothContainerDrawable") return
            val row = (view.parent as? View)?.parent as? View ?: return
            if (row.id <= 0) return
            val group = runCatching { row.resources.getResourceEntryName(row.id) }.getOrNull() ?: return
            val night = view.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
            val color = SimSelection.tint(group, night) ?: return
            if (previous?.first === background && previous.second == color) return
            if (previous?.first !== background && background.colorFilter != null) return
            // The phone app owns the indicator, click state and native smooth corners.
            // Tint only its fill. Do not add a second blur surface or change ImageView.src.
            background.mutate().colorFilter = android.graphics.BlendModeColorFilter(
                color, android.graphics.BlendMode.SRC_IN,
            )
            val fills = simFills ?: IdentityHashMap<View, Pair<Drawable, Int>>().also { simFills = it }
            fills[view] = background to color
        }

        /** Add a theme-aware scrim below page content and normalize only extreme text colors. */
        fun applySecondaryReadability(activity: Activity, host: ViewGroup, enabled: Boolean) {
            if (!enabled || isDevicePageActivity(activity)) {
                activity.removeAdditionalInstanceField(SECONDARY_READABILITY_ACTIVE)
                removeSecondaryReadability()
                return
            }
            val firstPass = !readabilityActive
            readabilityActive = true
            activity.setAdditionalInstanceField(SECONDARY_READABILITY_ACTIVE, true)
            val night = (activity.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            // Keep the wallpaper visible. The individual cards provide the stronger glass
            // surface, while this light scrim only protects headings between cards.
            val searchPrefs = isSearchPreferences(activity)
            val color = if (night) Color.argb(if (searchPrefs) 0x5C else 0x28, 18, 18, 22)
            else Color.argb(if (searchPrefs) 0x52 else 0x1c, 255, 255, 255)
            if (homeMode && media.setHomeScrim(color)) {
                (readabilityOverlay?.parent as? ViewGroup)?.removeView(readabilityOverlay)
                readabilityOverlay = null
            } else {
                val overlay = readabilityOverlay ?: View(activity).also {
                    it.isClickable = false
                    it.isFocusable = false
                    it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    readabilityOverlay = it
                }
                if ((overlay.background as? ColorDrawable)?.color != color) overlay.background = ColorDrawable(color)
                val currentParent = overlay.parent as? ViewGroup
                if (currentParent !== host) {
                    currentParent?.removeView(overlay)
                    val index = (host.indexOfChild(media) + 1).coerceAtLeast(0)
                    host.addView(overlay, index, ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ))
                }
            }
            val root = activity.findViewById<View>(android.R.id.content)
            // Include MIUIX's sibling title bar only for the secondary page's initial pass.
            applyReadabilityTree(activity, root, night, if (homeMode) root else host)
            installReadabilityRescan(activity, root)
            // Cards may have been inflated before the global background was attached. Re-run
            // the material router once after the Activity is marked as secondary.
            if (!homeMode || firstPass) DynamicCardBackgroundHook.refreshSecondary()
        }

        fun removeSecondaryReadability() {
            readabilityActive = false
            if (homeMode) media.setHomeScrim(null)
            searchStamp = null
            homeNames = null
            simFills?.values?.forEach { (fill, _) -> runCatching { fill.clearColorFilter() } }
            simFills = null
            maskedList?.let { list ->
                list.removeAdditionalInstanceField(SECURITY_MASK)
                list.invalidate()
            }
            maskedList = null
            readabilityGeneration++
            observedActivity?.removeAdditionalInstanceField(SECONDARY_READABILITY_ACTIVE)
            removeReadabilityRescan()
            for (view in secondaryHostViews) {
                runCatching { view.background = secondaryHostOriginals[view] }
            }
            secondaryHostViews.clear()
            secondaryHostOriginals.clear()
            for (view in glassSurfaceViews) {
                runCatching { DynamicSoftGlassDrawable.clearFromView(view) }
                runCatching { view.background = glassSurfaceOriginals[view] }
                glassSurfaceOriginalClips[view]?.let { original -> view.clipToOutline = original }
                if (glassSurfaceOriginalProviders.containsKey(view)) {
                    view.outlineProvider = glassSurfaceOriginalProviders[view]
                }
            }
            glassSurfaceViews.clear()
            glassSurfaceOriginals.clear()
            glassSurfaceOriginalClips.clear()
            glassSurfaceOriginalProviders.clear()
            (readabilityOverlay?.parent as? ViewGroup)?.removeView(readabilityOverlay)
            readabilityOverlay = null
            for (view in contrastTextViews) {
                val original = contrastOriginalColors[view] ?: continue
                runCatching { view.setTextColor(original) }
                if (contrastOriginalHints.containsKey(view)) {
                    runCatching { view.setHintTextColor(contrastOriginalHints[view]) }
                }
            }
            for ((view, night) in contrastShadows) {
                if (view.shadowColor == headingShadowColor(night)) view.setShadowLayer(0f, 0f, 0f, 0)
            }
            contrastShadows.clear()
            contrastTextViews.clear()
            contrastOriginalColors.clear()
            contrastOriginalHints.clear()
        }

        private fun removeReadabilityRescan() {
            readabilityListener?.let { listener ->
                val observer = readabilityListenerRoot?.viewTreeObserver
                if (observer != null && observer.isAlive) observer.removeOnGlobalLayoutListener(listener)
            }
            readabilityListener = null
            readabilityListenerRoot = null
            readabilityPostedTask?.let { task -> readabilityPostedRoot?.removeCallbacks(task) }
            readabilityPostedTask = null
            readabilityPostedRoot = null
            powerPreDraw?.let { l ->
                val o = powerPreDrawRoot?.viewTreeObserver
                if (o != null && o.isAlive) o.removeOnPreDrawListener(l)
            }
            powerPreDraw = null
            powerPreDrawRoot = null
            powerLastCount = -1
            powerFirstChild = null
            // Stopping the short layout watch does not detach the home session.
            // Preserve ownership of its transparent fills until teardown or replacement.
            if (!homeMode || !readabilityActive) styleStamps.clear()
        }

        private fun runReadabilityPass(activity: Activity, content: View) {
            val night = (activity.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            applyReadabilityTree(activity, content, night, content)
        }

        private fun applyReadabilityTree(activity: Activity, root: View?, night: Boolean, textRoot: View?) {
            if (homeMode) {
                if (root !is ViewGroup) return
                applySettingsHomeSearchGlass(activity, root, night)
                scanHome(root, root, night, 0, false)
                return
            }
            clearSecondaryHostBackgrounds(activity, root)
            clearKnownSecondaryContainerChildren(activity, root)
            applySecondaryGlassSurfaces(activity, root, night)
            applyContrastText(textRoot, night)
        }

        // One traversal. Recompute ancestry on every pass, including after recycling.
        private fun scanHome(view: View, root: ViewGroup, night: Boolean, inherited: Int, glass: Boolean) {
            val entry = homeEntry(view)
            if (view === root || entry?.host == true) clearHost(view)
            val span = homeSearchSpan(inherited, entry?.search == true, view.javaClass.name)
            if (view is TextView) {
                applyContrastText(view, night, span > 0 || view.id == android.R.id.input, glass)
            } else if (view is ViewGroup) {
                val inside = glass || glassSurfaceOriginals.containsKey(view)
                for (i in 0 until view.childCount) scanHome(view.getChildAt(i), root, night, span, inside)
            }
        }

        /** Re-scan late preference rows and give direct RecyclerView groups a rounded glass face. */
        private fun installReadabilityRescan(activity: Activity, root: View?) {
            val content = root ?: return
            val group = content as? ViewGroup ?: return
            val observer = group.viewTreeObserver
            if (!observer.isAlive) return
            // Home has an immediate pass and a 220ms fallback. Cover first layout,
            // then stop walking the tree for the account and scrollbar animations.
            if (homeMode) {
                val now = SystemClock.uptimeMillis()
                lastReadabilityAt = if (content.isLaidOut && !content.isLayoutRequested) now else 0L
                readabilityDeadline = now + 850L
            }
            if (readabilityListener == null) {
                // 省电与电池主页的耗电排行可随时展开/收起（查看更多应用），新出现的行要跟着
                // 重新上同一张玻璃卡，因此在页面停留期间持续监听布局；其它二级页仍用 5 秒窗口。
                val mobilePage = activity.javaClass.name == "com.android.phone.settings.MobileNetworkSettings"
                val keepWatching = mobilePage || activity.javaClass.name == "com.miui.powercenter.PowerMainActivity" ||
                    activity.javaClass.name == "com.miui.permcenter.privacycenter.PrivacySafetyActivity"
                if (!homeMode) {
                    readabilityDeadline = if (keepWatching) Long.MAX_VALUE
                    else SystemClock.uptimeMillis() + 5000L
                }
                // Merge layout notifications into the existing before-draw pass. A layout
                // can also affect views outside the list, so row stamps alone aren't enough.
                var layoutPending = false
                val generation = readabilityGeneration
                val listener = ViewTreeObserver.OnGlobalLayoutListener {
                    if (!readabilityActive || generation != readabilityGeneration ||
                        isDevicePageActivity(activity)
                    ) {
                        removeReadabilityRescan()
                        return@OnGlobalLayoutListener
                    }
                    val now = SystemClock.uptimeMillis()
                    if (now > readabilityDeadline) {
                        removeReadabilityRescan()
                        return@OnGlobalLayoutListener
                    }
                    if (!keepWatching && now - lastReadabilityAt < 160L) return@OnGlobalLayoutListener
                    lastReadabilityAt = now
                    if (keepWatching && powerPreDraw != null) layoutPending = true
                    else runReadabilityPass(activity, content)
                }
                readabilityListener = listener
                readabilityListenerRoot = group
                observer.addOnGlobalLayoutListener(listener)
                if (keepWatching) {
                    // 在绘制前检查 RecyclerView：只要子项数量或滚动位置变了（展开更多应用、
                    // 滚动回收复用出新行），当场同步补一次玻璃样式再交给这一帧绘制，
                    // 不再等全局布局回调/160ms 节流，所以新行不会先以透明底露出来。
                    fun findRecycler(node: View): ViewGroup? {
                        if (node is ViewGroup && node.javaClass.name.contains("RecyclerView")) return node
                        if (node is ViewGroup) {
                            for (i in 0 until node.childCount) findRecycler(node.getChildAt(i))?.let { return it }
                        }
                        return null
                    }
                    val rv = findRecycler(group)
                    if (rv != null) {
                        val pre = ViewTreeObserver.OnPreDrawListener {
                            if (!readabilityActive || generation != readabilityGeneration) {
                                true
                            } else {
                                // 性能：不再每滚动一帧就整树重刷。只做 O(子项数) 的身份比较：
                                // 子项数量变了（展开/收起/新行）、首个可见子项换了（分组首尾圆角归属
                                // 可能变），或某个我们上过色/清过底的 View 的背景被原生重新绑定覆盖了
                                // （回收复用），才同步补一次；其余帧零分配、零重绘。
                                val count = rv.childCount
                                val first = if (count > 0) rv.getChildAt(0) else null
                                fun stampDirty(node: View, depth: Int): Boolean {
                                    val stamp = styleStamps[node]
                                    if (stamp != null && node.background !== stamp) return true
                                    if (depth < 2 && node is ViewGroup) {
                                        for (i in 0 until node.childCount) {
                                            if (stampDirty(node.getChildAt(i), depth + 1)) return true
                                        }
                                    }
                                    return false
                                }
                                var dirty = layoutPending || count != powerLastCount || first !== powerFirstChild
                                // The SIM layout has fixed child roles. Listening for a layout or a
                            // visible row change is enough. A replaced inner drawable must never
                            // re-arm a full traversal on every subsequent frame.
                            if (!mobilePage && !dirty) {
                                    for (i in 0 until count) {
                                        if (stampDirty(rv.getChildAt(i), 0)) { dirty = true; break }
                                    }
                                }
                                if (dirty) {
                                    layoutPending = false
                                    powerLastCount = count
                                    powerFirstChild = first
                                    if (!activity.isFinishing && !activity.isDestroyed && !isDevicePageActivity(activity)) {
                                        runReadabilityPass(activity, content)
                                    }
                                }
                                true
                            }
                        }
                        observer.addOnPreDrawListener(pre)
                        powerPreDraw = pre
                        powerPreDrawRoot = group
                    }
                }
            }
            // A pending pass must not outlive the secondary-page session: the same Activity
            // can switch to the My Device card channel inside the 220 ms delay.
            readabilityPostedTask?.let { task -> readabilityPostedRoot?.removeCallbacks(task) }
            val generation = readabilityGeneration
            val task = Runnable {
                readabilityPostedTask = null
                readabilityPostedRoot = null
                if (!readabilityActive || generation != readabilityGeneration) return@Runnable
                if (activity.isFinishing || activity.isDestroyed) return@Runnable
                if (isDevicePageActivity(activity)) {
                    removeReadabilityRescan()
                    return@Runnable
                }
                runReadabilityPass(activity, content)
            }
            readabilityPostedRoot = content
            readabilityPostedTask = task
            content.postDelayed(task, 220L)
        }

        /** Keep the Settings home search field as one dedicated glass surface. */
        private fun applySettingsHomeSearchGlass(activity: Activity, root: View?, night: Boolean) {
            val content = root as? ViewGroup ?: return
            val inputAreaId = runCatching {
                activity.resources.getIdentifier("inputArea", "id", "android")
            }.getOrDefault(0)
            val inputArea = if (inputAreaId != 0) content.findViewById<View>(inputAreaId) else null
            val target = inputArea?.takeIf { it.background != null } ?: run {
                val stubId = runCatching {
                    activity.resources.getIdentifier("search_mode_stub", "id", activity.packageName)
                }.getOrDefault(0)
                if (stubId != 0) content.findViewById<View>(stubId) else null
            } ?: return
            val density = activity.resources.displayMetrics.density
            if (target.isAttachedToWindow && target.clipToOutline &&
                target.outlineProvider === ViewOutlineProvider.BACKGROUND &&
                searchStamp?.matches(target, target.background, night, density) == true
            ) return
            if (!glassSurfaceOriginals.containsKey(target)) {
                glassSurfaceOriginals[target] = target.background
                glassSurfaceOriginalClips[target] = target.clipToOutline
                glassSurfaceOriginalProviders[target] = target.outlineProvider
                glassSurfaceViews.add(target)
            }
            val fill = if (night) Color.argb(0x94, 28, 29, 33)
            else Color.argb(0x88, 184, 188, 194)
            val fillDrawable = android.graphics.drawable.GradientDrawable().apply {
                setColor(fill)
                cornerRadius = 28f * density
                setStroke(density.toInt().coerceAtLeast(1),
                    if (night) Color.argb(0x38, 255, 255, 255)
                    else Color.argb(0x28, 255, 255, 255))
            }
            target.background = fillDrawable
            target.clipToOutline = true
            target.outlineProvider = ViewOutlineProvider.BACKGROUND
            val applied = DynamicSoftGlassDrawable.applyToView(
                target,
                fill,
                com.ciallo.hyperbackground.appearance.SoftGlassParams(
                    blurRadiusDp = if (night) 30 else 36,
                    transparency = if (night) -4.0 else -8.0,
                    edgeThickness = 0.8,
                    directionalLightIntensity = 1.0,
                    backgroundBrightness = if (night) 0.0 else 0.03,
                ),
                density,
                clearBackground = false,
            )
            searchStamp = if (applied && target.background === fillDrawable)
                HomeSearchStamp(target, fillDrawable, night, density) else null
        }

        private fun applySecondaryGlassSurfaces(activity: Activity, root: View?, night: Boolean) {
            val content = root as? ViewGroup ?: return
            val mobilePage = activity.javaClass.name == "com.android.phone.settings.MobileNetworkSettings"
            val density = activity.resources.displayMetrics.density
            val minWidth = activity.resources.displayMetrics.widthPixels * 0.70f
            val settingsHome = activity.packageName == BackgroundContract.PACKAGE_SETTINGS &&
                activity.javaClass.name == "com.android.settings.MiuiSettings"
            // Settings home owns native CardItemDecoration group bounds. Let the card hook
            // paint those connected groups so the account, network and standalone sections
            // retain their original outer corners instead of becoming per-row pills.
            if (settingsHome) {
                applySettingsHomeSearchGlass(activity, content, night)
                return
            }
            val relaxedPage = when (activity.javaClass.name) {
                "com.android.settings.MiuiSoundSettingsActivity",
                "com.android.settings.Settings\$ConfigureNotificationSettingsActivity",
                "com.android.settings.Settings\$DisplaySettingsActivity",
                "com.android.settings.Settings\$ManageApplicationsActivity",
                "com.android.settings.Settings\$PrivacyDashboardActivity",
                "com.android.settings.Settings\$SecurityDashboardActivity",
                "com.android.settings.Settings\$BatterySaverSettingsActivity",
                "com.miui.permcenter.privacycenter.PrivacySafetyActivity",
                "com.miui.appmanager.AppManagerMainActivity",
                "com.miui.powercenter.PowerMainActivity" -> true
                // Most Settings secondary pages are hosted by this single activity.
                // Keep the relaxed short-card threshold for it, while the explicit
                // resource-name filter below decides which surfaces are eligible.
                "com.android.settings.SubSettings" -> true
                else -> false
            }
            // Several secondary pages use short preference cards or a ScrollView instead
            // of a RecyclerView. Keep the normal threshold for other pages and relax only
            // the known Settings surfaces with an additional card-shape/resource check.
            val minHeight = (if (relaxedPage) 64f else 96f) * density
            val maxHeight = activity.resources.displayMetrics.heightPixels * 0.48f
            val explicitSurfaceNames = setOf(
                "pc_main_root", "feature_root", "pc_battery_chart_root",
                "application_settings", "application_list", "apps_list_container",
                "app_list_recyclerview", "batterycard", "groupbatterycard",
                "battery_info_scroll", "power_mode_settings",
                "privacy_settings", "privacy_protection_settings", "l_privacy_settings",
                "security_settings", "notification_list_wrapper",
                // 通知与状态栏三张说明卡（锁屏通知/悬浮通知/桌面角标）的原生背景 drawable 自带
                // 插画 UI，换成我们的纯色玻璃后插画就没了，因此不列入玻璃/清底名单，保留原生卡片。
                "ringtone_notification", "ringtone_call", "ringtone_alarm",
            )
            // A neutral gray tint keeps wallpaper detail visible and avoids the old
            // near-opaque white film that washed out secondary text in light mode.
            val fillColor = if (night) Color.argb(0x94, 28, 29, 33)
            else Color.argb(0x88, 184, 188, 194)
            val radius = 28f * density
            val glass = com.ciallo.hyperbackground.appearance.SoftGlassParams(
                blurRadiusDp = if (night) 34 else 42,
                transparency = if (night) -8.0 else -12.0,
                edgeThickness = 0.8,
                directionalLightIntensity = 1.0,
                backgroundBrightness = if (night) 0.0 else 0.04,
            )

            fun apply(view: View, cornerRadii: FloatArray? = null, tintOverride: Int? = null, shader: Boolean = true) {
                val tint = tintOverride ?: fillColor
                // Reuse our own fully rounded surface across repeated layout notifications.
                // A host rebind, density change, theme change or new corner mask still repaints.
                if (shader && cornerRadii == null) {
                    val existing = styleStamps[view] as? android.graphics.drawable.GradientDrawable
                    if (existing != null && view.background === existing && existing.cornerRadius == radius &&
                        existing.color?.defaultColor == tint && view.clipToOutline &&
                        view.outlineProvider === ViewOutlineProvider.BACKGROUND) return
                }
                if (!glassSurfaceOriginals.containsKey(view)) {
                    glassSurfaceOriginals[view] = view.background
                    glassSurfaceOriginalClips[view] = view.clipToOutline
                    glassSurfaceOriginalProviders[view] = view.outlineProvider
                    glassSurfaceViews.add(view)
                }
                val drawable = android.graphics.drawable.GradientDrawable().apply {
                    setColor(tint)
                    // Preserve the original rounded-card silhouette for every item. The
                    // secondary pages use the same per-card rounded glass treatment.
                    if (cornerRadii == null) cornerRadius = radius
                    else setCornerRadii(cornerRadii)
                    // No drawable outline here: the Bionics glass shader (edgeThickness /
                    // highlight) already draws the single card edge. A drawable stroke on top
                    // of it shows up as a second nested border ("套边").
                }
                if (mobilePage) {
                    DynamicCardBackgroundHook.setCustomCardBackground(view, drawable)
                } else {
                    view.background = drawable
                }
                styleStamps[view] = drawable
                view.clipToOutline = true
                view.outlineProvider = ViewOutlineProvider.BACKGROUND
                // Pass the same tint through the native shader. The previous three-argument
                // overload cleared shader tint channels, leaving the hardcoded white fill in
                // charge of the visible color. Keep the shaped tint drawable as the outline
                // source because the native shader does not preserve middle-row corner masks.
                if (shader) {
                    DynamicSoftGlassDrawable.applyToView(
                        view, tint, glass, density,
                    clearBackground = true,
                    )
                }
            }

            fun isModePreviewGroup(view: View): Boolean {
                val entryName = if (view.id != View.NO_ID) {
                    runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()
                } else null
                if (entryName == "light_mode_enable" || entryName == "dark_mode_enable" ||
                    entryName == "light_mode_outer_view" || entryName == "dark_mode_outer_view" ||
                    entryName == "light_mode_view" || entryName == "dark_mode_view"
                ) return true
                if (view is ViewGroup) {
                    for (index in 0 until view.childCount) {
                        if (isModePreviewGroup(view.getChildAt(index))) return true
                    }
                }
                return false
            }

            // The full-width HyperCellLayout is a tray, not a card.
            fun isRingtoneCardBase(view: View): Boolean {
                if (view.id <= 0) return false
                return runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull() ==
                    "ringtone_settings_card"
            }

            fun isNonGlassControl(view: View): Boolean {
                val name = if (view.id == View.NO_ID) "" else runCatching {
                    view.resources.getResourceEntryName(view.id).lowercase()
                }.getOrDefault("")
                return containsAny(name, "volume", "slider", "seekbar", "brightness", "media_volume")
            }

            fun isLikelySecondaryCard(view: View): Boolean {
                if (!relaxedPage || view !is ViewGroup || view.childCount == 0) return false
                val name = if (view.id == View.NO_ID) "" else runCatching {
                    view.resources.getResourceEntryName(view.id).lowercase()
                }.getOrDefault("")
                // PowerMainActivity already supplies one glass surface through feature_root.
                // Do not add a second rounded drawable to the current-mode child, otherwise
                // its top and bottom edges render as a duplicated base under the same card.
                if (name == "pl_current_mode") return false
                if (name in explicitSurfaceNames) return true
                val cls = view.javaClass.name.lowercase()
                if (containsAny(name, "scroll", "recycler", "list", "root", "content", "header", "search")) {
                    return false
                }
                if (containsAny(name, "card", "panel", "outer", "ringtone", "notification", "alarm", "call",
                        "privacy", "security", "battery", "application", "display", "mode")) return true
                if (containsAny(cls, "cardview", "smoothframelayout", "roundrect", "card")) return true
                val backgroundName = view.background?.javaClass?.name?.lowercase() ?: return false
                return containsAny(backgroundName, "roundrect", "smoothcontainer", "card")
            }

            /*
             * DisplaySettingsActivity has two preference groups whose native MIUIX
             * CardItemDecoration paints a white group base behind the item views. The
             * decoration is not represented as a View, so styling only the item that
             * owns the slider or the first switch leaves a second white layer visible.
             * Identify the two short groups from their visible labels and style every
             * item in the group. This is deliberately scoped to this Activity and runs
             * once per readability pass, so it does not add a polling path or touch the
             * launcher / device-information pages.
             */
            val displayGroupedViews = IdentityHashMap<View, Boolean>()

            fun displayText(view: View): String {
                val text = StringBuilder()
                fun collect(node: View) {
                    if (node is TextView) text.append(' ').append(node.text ?: "")
                    node.contentDescription?.let { text.append(' ').append(it) }
                    if (node is ViewGroup) {
                        for (index in 0 until node.childCount) collect(node.getChildAt(index))
                    }
                }
                collect(view)
                return text.toString()
            }

            fun findDisplayRecycler(view: View): ViewGroup? {
                val className = view.javaClass.name
                val entryName = if (view.id != View.NO_ID) runCatching {
                    view.resources.getResourceEntryName(view.id).lowercase()
                }.getOrDefault("") else ""
                if (view is ViewGroup &&
                    (className.contains("RecyclerView") || entryName == "recycler_view")) {
                    return view
                }
                if (view is ViewGroup) {
                    for (index in 0 until view.childCount) {
                        findDisplayRecycler(view.getChildAt(index))?.let { return it }
                    }
                }
                return null
            }

            // Search's legacy preference list has no usable group-mask API. Keep headers
            // outside the card, group touching cells and avoid a live blur layer per row.
            if (isSearchPreferences(activity)) {
                val list = findDisplayRecycler(content) ?: return
                val tint = if (night) Color.argb(0xB6, 30, 31, 35) else Color.argb(0xC4, 245, 246, 249)
                fun cell(index: Int): View? {
                    if (index !in 0 until list.childCount) return null
                    val row = list.getChildAt(index)
                    return row.takeIf { it.javaClass.name == "miuix.flexible.view.HyperCellLayout" &&
                        it.width >= minWidth && it.height > 0 && it.visibility == View.VISIBLE }
                }
                for (i in 0 until list.childCount) {
                    val row = cell(i) ?: continue
                    val top = if (cell(i - 1)?.bottom == row.top) 0f else radius
                    val bottom = if (cell(i + 1)?.top == row.bottom) 0f else radius
                    val old = styleStamps[row] as? android.graphics.drawable.GradientDrawable
                    if (old != null && old === row.background && old.color?.defaultColor == tint) {
                        val corners = old.cornerRadii
                        if (corners != null && corners[0] == top && corners[4] == bottom) continue
                    }
                    apply(row, floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom),
                        tintOverride = tint, shader = false)
                }
                return
            }

            fun applyDisplayGroup(rows: List<View>) {
                if (rows.size < 2) return
                val usable = rows.filter { it.width >= minWidth && it.height >= minHeight }
                if (usable.size < 2) return
                usable.forEachIndexed { index, row ->
                    val top = index == 0
                    val bottom = index == usable.lastIndex
                    val topRadius = if (top) radius else 0f
                    val bottomRadius = if (bottom) radius else 0f
                    displayGroupedViews[row] = true
                    apply(row, floatArrayOf(
                        topRadius, topRadius,
                        topRadius, topRadius,
                        bottomRadius, bottomRadius,
                        bottomRadius, bottomRadius,
                    ))
                }
            }

            if (activity.javaClass.name == "com.android.settings.Settings\$DisplaySettingsActivity") {
                val recycler = findDisplayRecycler(content)
                // MIUIX preference lists paint a whole group as one card through their group
                // decoration; the card router re-skins that single card. Per-row glass here
                // would stack a second rounded card above the group (Display & Brightness).
                // Keep the row-group workaround only for lists without a group decoration.
                if (recycler != null && !DynamicCardMaterialHook.hasGroupDecoration(recycler)) {
                    val rows = (0 until recycler.childCount).map { recycler.getChildAt(it) }
                    fun rowWithLabel(label: String): View? = rows.firstOrNull {
                        displayText(it).contains(label)
                    }
                    val materialRows = listOfNotNull(
                        rowWithLabel("高级材质"), rowWithLabel("材质风格"),
                    ).distinct()
                    val brightnessRows = listOfNotNull(
                        rowWithLabel("屏幕亮度"), rowWithLabel("自动调整亮度"), rowWithLabel("阳光模式"),
                    ).distinct()
                    applyDisplayGroup(materialRows)
                    applyDisplayGroup(brightnessRows)
                }
            }

            fun isDeviceVersionCardHost(view: View): Boolean {
                if (view.id == View.NO_ID || view.id == 0) return false
                if (!view.javaClass.name.contains("MiuiVersionCard")) return false
                return runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull() ==
                    "miui_version_card_view"
            }

            val powerPage = activity.javaClass.name == "com.miui.powercenter.PowerMainActivity"
            val privacyPage = activity.javaClass.name == "com.miui.permcenter.privacycenter.PrivacySafetyActivity"
            val soundPage = activity.javaClass.name == "com.android.settings.MiuiSoundSettingsActivity"
            val feedbackPage = activity.javaClass.name == "com.miui.feedback.HomeActivity"
            val linkPage = activity.javaClass.name ==
                "com.miui.circulate.world.ui.connectivitysettings.ConnectivityActivity"
            // Shared solid tint across the ranking. No blur nodes or individual highlights per row.
            val rankTint = if (night) Color.argb(0xAD, 28, 29, 33) else Color.argb(0xB5, 230, 233, 237)
            fun isRankFooter(row: View): Boolean {
                // feature_root also has fl_more_feature, but it is a HyperCellLayout for
                // battery features. Only the ranking's footer wraps a single FrameLayout.
                if (row !is ViewGroup || row.childCount != 1) return false
                val child = row.getChildAt(0)
                return child is FrameLayout && child.id > 0 &&
                    runCatching { child.resources.getResourceEntryName(child.id) }.getOrNull() == "fl_more_feature"
            }

            fun walk(view: View, parentIsRecycler: Boolean = false, groupRows: Boolean = false) {
                // My Device's MiuiVersionCard is a scroll-aware overlay host that owns its
                // own top card. Re-skinning it as a secondary-page card paints a full-height
                // glass plate over the scroll content, so keep that subtree native.
                if (isDeviceVersionCardHost(view)) return
                // The native tiles already have independent surfaces. Keep their cleared gutters open.
                if (privacyPage && isPrivacyMosaic(view)) return
                // The feedback page places its search prompt outside the RecyclerView.
                // Style just the inset input, leaving edit mode and submit actions native.
                if (feedbackPage && view is ViewGroup && view.id > 0 && view.width >= minWidth &&
                    view.height > 0 && runCatching { view.resources.getResourceEntryName(view.id) }
                        .getOrNull() == "inputArea"
                ) {
                    apply(view)
                    return
                }
                // The first MiLink row is full bleed. Only its inset illustration and
                // caption share a card. The remaining rows use MIUIX group bounds.
                if (linkPage && parentIsRecycler && view is ViewGroup && view.childCount == 1) {
                    val inset = view.getChildAt(0) as? ViewGroup
                    if (inset != null && inset.childCount >= 2 && inset.width >= minWidth &&
                        inset.width < view.width && runCatching {
                            inset.resources.getResourceEntryName(inset.getChildAt(0).id) == "connection_image_view" &&
                                inset.resources.getResourceEntryName(inset.getChildAt(1).id) == "summary"
                        }.getOrDefault(false)
                    ) {
                        apply(inset)
                        return
                    }
                }
                // The three ringtone tiles are half-width even in grouped MIUIX lists.
                // Style only the tile roots and leave the gutters, icons and volume controls alone.
                if (soundPage && view is ViewGroup && isRingtoneCardBase(view)) {
                    for (i in 0 until view.childCount) {
                        val tile = view.getChildAt(i) as? ViewGroup ?: continue
                        if (tile.id <= 0 || tile.width <= 0 || tile.height <= 0) continue
                        when (runCatching { tile.resources.getResourceEntryName(tile.id) }.getOrNull()) {
                            "ringtone_notification", "ringtone_call", "ringtone_alarm" -> apply(tile)
                        }
                    }
                    return
                }
                val fallbackCard = isLikelySecondaryCard(view)
                val explicitCard = view.id != View.NO_ID && runCatching {
                    view.resources.getResourceEntryName(view.id).lowercase() in explicitSurfaceNames
                }.getOrDefault(false)
                val widthMatches = view.width >= minWidth
                val heightMatches = view.height <= maxHeight ||
                    (explicitCard && view.height <= activity.resources.displayMetrics.heightPixels * 0.95f)
                val displayGrouped = displayGroupedViews.containsKey(view)
                // 应用设置 (AppManager) 的吸顶头 top_container 不铺任何底（玻璃带/模糊带也不要）：
                // 胶囊与三功能卡自身保留原生玻璃面，头部其余区域直接透出壁纸。
                // 省电与电池顶部绿色充电动画卡：原生自带大圆角渐变，外面再套深色玻璃会在
                // 四角露出一块方形深色底，跳过它及内部图表加载层，只保留原生绿色卡。
                val powerName = if (powerPage && view.id > 0)
                    runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull() else null
                val powerNativeCard = powerName == "pc_battery_view_layout" ||
                    powerName == "battery_chart_loading_container" || powerName == "pc_main_root"
                // 移动网络页：这些匿名 LinearLayout 只是「外层容器」，真正带圆角的是里面的
                // sim_1/sim_2 或 default_voice/default_data 卡片；容器自身不能再套一层玻璃，
                // 否则暗底会从卡片四周/间隙露成一块黑底托盘。
                val mobileWrapper = mobilePage && isMobileCardWrapper(view)
                // 两张 SIM 卡自身（sim_1/sim_2，546×480）需要可读性深色玻璃卡；外层匿名容器保持透明。
                val mobileSimCard = mobilePage && view.id != View.NO_ID && when (
                    runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()
                ) {
                    "sim_1", "sim_2" -> true
                    else -> false
                }
                // Only direct list rows can be toggles. Avoid searching nested row containers.
                val powerToggle = powerPage && parentIsRecycler && isRankFooter(view)
                if (!displayGrouped && !powerNativeCard && !mobileWrapper && (!groupRows || mobileSimCard) &&
                    (parentIsRecycler || fallbackCard || powerToggle || mobileSimCard) && view is ViewGroup &&
                    (widthMatches || mobileSimCard) && (view.height >= minHeight || powerToggle) &&
                    heightMatches && view.childCount > 0 &&
                    !view.javaClass.name.contains("ActionBar") &&
                    !isModePreviewGroup(view) &&
                    !isNonGlassControl(view)
                ) {
                    val powerRow = powerName == "pc_consueme_list_root"
                    if (powerRow || powerToggle) {
                        // 耗电排行：把连续的多行（含底部「查看更多应用/收起」这一行）合成一张
                        // 玻璃卡（首行圆上角、末行圆下角、中间不圆角）。
                        val r = 28f * density
                        var firstRow = !powerToggle
                        var lastRow = true
                        val parent = view.parent as? ViewGroup
                        if (powerRow && parent != null) {
                            for (i in 0 until parent.childCount) {
                                val c = parent.getChildAt(i)
                                if (c === view) continue
                                if (c.id == view.id && c.top < view.top) firstRow = false
                                if (c.top > view.top && (c.id == view.id || isRankFooter(c))) lastRow = false
                                if (!firstRow && !lastRow) break
                            }
                        }
                        val radii = FloatArray(8)
                        if (firstRow) { radii[0] = r; radii[1] = r; radii[2] = r; radii[3] = r }
                        if (lastRow) { radii[4] = r; radii[5] = r; radii[6] = r; radii[7] = r }
                        apply(view, radii, rankTint, shader = false)
                    } else {
                        apply(view)
                    }
                }
                if (view is ViewGroup) {
                    val recycler = view.javaClass.name.contains("RecyclerView")
                    // Rows inside a MIUIX group-decorated list are painted by the single group
                    // card already (see DynamicCardBackgroundHook). Adding per-row glass on top
                    // of it stacks a second rounded card (Display & Brightness, others).
                    // PowerMainActivity's list sections (feature_root / chart / consumption)
                    // are page cards, not preference rows and have no row/group stacking.
                    val groupRowsHere = recycler && activity.javaClass.name !=
                        "com.miui.powercenter.PowerMainActivity" &&
                        DynamicCardMaterialHook.hasGroupDecoration(view)
                    for (index in 0 until view.childCount) {
                        walk(view.getChildAt(index), recycler, groupRows || groupRowsHere)
                    }
                }
            }
            walk(content)
        }

        // Both passes must identify the same anonymous wrapper. Avoid allocating
        // a collection of resource names for every child in the hierarchy.
        private fun isMobileCardWrapper(view: View): Boolean {
            if (view !is ViewGroup || view.id != View.NO_ID) return false
            for (index in 0 until view.childCount) {
                val id = view.getChildAt(index).id
                if (id == View.NO_ID) continue
                when (runCatching { view.resources.getResourceEntryName(id) }.getOrNull()) {
                    "sim_1", "default_voice", "default_data" -> return true
                }
            }
            return false
        }

        private fun isPrivacyMosaic(view: View): Boolean {
            if (view !is ViewGroup || !view.javaClass.name.contains("ConstraintLayout")) return false
            for (i in 0 until view.childCount) {
                val id = view.getChildAt(i).id
                if (id <= 0) continue
                when (runCatching { view.resources.getResourceEntryName(id) }.getOrNull()) {
                    "behavior_location", "behavior_mic", "behavior_camera" -> return true
                }
            }
            return false
        }

        /** Remove only the opaque Settings containers below the wallpaper host. */
        private fun clearHost(view: View) {
            if (!secondaryHostOriginals.containsKey(view)) {
                    secondaryHostOriginals[view] = view.background
                    secondaryHostViews.add(view)
                }
                val bg = view.background
                if (bg != null && !(bg is ColorDrawable && bg.color == Color.TRANSPARENT && styleStamps[view] === bg)) {
                    val cleared = ColorDrawable(Color.TRANSPARENT)
                    view.background = cleared
                    styleStamps[view] = cleared
                }
        }

        private fun clearSecondaryHostBackgrounds(activity: Activity, root: View?) {
            val content = root as? ViewGroup ?: return
            val mobilePage = activity.javaClass.name == "com.android.phone.settings.MobileNetworkSettings"
            val feedback = activity.javaClass.name == "com.miui.feedback.HomeActivity"
            fun clear(view: View) {
                val name = if (view.id == View.NO_ID) "" else runCatching {
                    view.resources.getResourceEntryName(view.id)
                }.getOrDefault("")
                val appManagerTop = activity.javaClass.name.contains("AppManagerMainActivity") &&
                    name == "top_container"
                // 隐私与安全 → 「近7天权限使用记录」的三块磁贴（位置/麦克风/相机）放在一个匿名
                // ConstraintLayout 里，该容器自带纯黑不透明底；三块磁贴各自已是圆角玻璃，容器
                // 的黑底就从磁贴间隙与四角露成一块黑框。这里只清掉容器的黑底。
                val privacyMosaic = activity.javaClass.name == "com.miui.permcenter.privacycenter.PrivacySafetyActivity" &&
                    isPrivacyMosaic(view)
                if (privacyMosaic) {
                    val list = view.parent as? ViewGroup
                    if (list != null && list.javaClass.name.contains("RecyclerView")) {
                        markSecurityMask(list, view)
                    }
                    if (!secondaryHostOriginals.containsKey(view) || styleStamps[view] !== view.background) {
                        DynamicSoftGlassDrawable.clearFromView(view)
                    }
                } else if (name == "list_view_test" && view is ViewGroup &&
                    activity.javaClass.name == "com.miui.powercenter.PowerMainActivity" &&
                    view.javaClass.name.contains("RecyclerView")
                ) {
                    markSecurityMask(view, view)
                }
                // 移动网络页：两个匿名 LinearLayout 只是布局容器（里面才是 SIM 卡 / 默认拨号卡与
                // 上网卡自身的圆角卡），原生底是深色，会从子卡间隙露成黑框；清成透明。
                val mobileWrapper = mobilePage && isMobileCardWrapper(view)
                val ringtoneTray = name == "ringtone_settings_card" &&
                    activity.javaClass.name == "com.android.settings.MiuiSoundSettingsActivity"
                // Feedback nests a second ActionBarOverlayLayout and an opaque footer mask.
                // Leave submit/search controls and the FAQ item backgrounds alone.
                val feedbackHost = feedback && view is ViewGroup && when (name) {
                    "fl_parent", "action_bar_overlay_layout", "content", "nested_header",
                    "sb_frequent_question", "rv_frequent_question", "btn_mask_layout" -> true
                    "" -> (view.parent as? View)?.id == android.R.id.content
                    else -> false
                }
                if (view === content || name in transparentHostNames || appManagerTop || privacyMosaic || mobileWrapper ||
                    ringtoneTray || feedbackHost) {
                    clearHost(view)
                if (activity.javaClass.name.contains("AppManagerMainActivity") &&
                        (appManagerTop || name == "top_view" || name == "functions_container" ||
                            name == "app_manager_list_view") && view.foreground != null
                    ) view.foreground = null
                }
                if (view is ViewGroup) {
                    for (index in 0 until view.childCount) clear(view.getChildAt(index))
                }
            }
            clear(content)
            // AppManagerMainActivity adds an anonymous full-page RelativeLayout directly
            // below android.R.id.content. It is the remaining opaque layer beneath the
            // list. Clear only that measured full-page child so top_container and row
            // surfaces keep their own rounded glass backgrounds.
            if (activity.javaClass.name.contains("AppManagerMainActivity")) {
                fun containsResource(view: View, target: String): Boolean {
                    val name = if (view.id == View.NO_ID) "" else runCatching {
                        view.resources.getResourceEntryName(view.id)
                    }.getOrDefault("")
                    if (name == target) return true
                    return (view as? ViewGroup)?.let { group ->
                        (0 until group.childCount).any { containsResource(group.getChildAt(it), target) }
                    } ?: false
                }
                fun clearAnonymousFullPageLayers(parent: ViewGroup) {
                    for (index in 0 until parent.childCount) {
                        val child = parent.getChildAt(index)
                        if (child.id == View.NO_ID &&
                            child.width >= content.width * 0.9f &&
                            child.height >= content.height * 0.9f &&
                            !containsResource(child, "top_container")
                        ) {
                            if (!secondaryHostOriginals.containsKey(child)) {
                                secondaryHostOriginals[child] = child.background
                                secondaryHostViews.add(child)
                            }
                            if (child.background != null) child.background = ColorDrawable(Color.TRANSPARENT)
                            if (child.foreground != null) child.foreground = null
                        }
                        if (child is ViewGroup) clearAnonymousFullPageLayers(child)
                    }
                }
                for (index in 0 until content.childCount) {
                    val child = content.getChildAt(index)
                    if (child is ViewGroup && child.id == View.NO_ID &&
                        child.width >= content.width * 0.9f &&
                        child.height >= content.height * 0.9f
                    ) {
                        if (!secondaryHostOriginals.containsKey(child)) {
                            secondaryHostOriginals[child] = child.background
                            secondaryHostViews.add(child)
                        }
                        if (child.background != null) child.background = ColorDrawable(Color.TRANSPARENT)
                        if (child.foreground != null) child.foreground = null
                    }
                }
                clearAnonymousFullPageLayers(content)
            }
        }

        /** Remove opaque child fills only inside verified secondary-page containers. */
        private fun clearKnownSecondaryContainerChildren(activity: Activity, root: View?) {
            val content = root as? ViewGroup ?: return
            val mobile = activity.javaClass.name == "com.android.phone.settings.MobileNetworkSettings"
            val sound = activity.javaClass.name == "com.android.settings.MiuiSoundSettingsActivity"
            val names = setOf(
                "pc_main_root", "feature_root", "pc_battery_chart_root",
                "application_settings", "application_list", "apps_list_container",
                "app_list_recyclerview", "batterycard", "groupbatterycard",
                "battery_info_scroll", "power_mode_settings",
                "privacy_settings", "privacy_protection_settings", "l_privacy_settings",
                "security_settings", "notification_list_wrapper",
                // 通知与状态栏三张说明卡（锁屏通知/悬浮通知/桌面角标）的原生背景 drawable 自带
                // 插画 UI，换成我们的纯色玻璃后插画就没了，因此不列入玻璃/清底名单，保留原生卡片。
            )
            fun saveTransparent(view: View) {
                if (!secondaryHostOriginals.containsKey(view)) {
                    secondaryHostOriginals[view] = view.background
                    secondaryHostViews.add(view)
                }
                val bg = view.background ?: return
                if (bg is ColorDrawable && bg.color == Color.TRANSPARENT) return
                val cleared = ColorDrawable(Color.TRANSPARENT)
                DynamicCardBackgroundHook.setCustomCardBackground(view, cleared)
                styleStamps[view] = cleared
            }
            fun walk(view: View) {
                val name = if (view.id == View.NO_ID) "" else runCatching {
                    view.resources.getResourceEntryName(view.id).lowercase()
                }.getOrDefault("")
                // Both layouts put the solid day / translucent night fill inside
                // the tile. Keep the outer glass, native touch target and divider.
                if (mobile && view.javaClass.name == SimSelection.VIEW) {
                    tintSimSelection(view)
                } else if (mobile && (name == "sim_1" || name == "sim_2") && view is ViewGroup) {
                    for (i in 0 until view.childCount) {
                        val child = view.getChildAt(i)
                        if (child !is ViewGroup || child.id <= 0 || child.background == null) continue
                        when (runCatching { child.resources.getResourceEntryName(child.id) }.getOrNull()) {
                            "sim_info", "extra_info" -> saveTransparent(child)
                        }
                    }
                } else if (sound && (name == "ringtone_notification" || name == "ringtone_call" ||
                    name == "ringtone_alarm") && view is ViewGroup) {
                    for (i in 0 until view.childCount) {
                        val child = view.getChildAt(i)
                        if (child.id <= 0 && child.background != null &&
                            child.javaClass.name == "miuix.flexible.view.HyperCellLayout"
                        ) saveTransparent(child)
                    }
                } else if (name in names && view is ViewGroup) {
                    for (index in 0 until view.childCount) {
                        val child = view.getChildAt(index)
                        if (child.background != null) saveTransparent(child)
                    }
                }
                if (view is ViewGroup) {
                    for (index in 0 until view.childCount) walk(view.getChildAt(index))
                }
            }
            walk(content)
        }

        private fun isInsideGlassSurface(view: View): Boolean {
            var parent = view.parent
            while (parent is ViewGroup) {
                if (glassSurfaceOriginals.containsKey(parent)) return true
                parent = parent.parent
            }
            return false
        }

        private fun headingShadowColor(night: Boolean) =
            if (night) Color.argb(222, 0, 0, 0) else Color.argb(234, 255, 255, 255)

        private fun isWallpaperHeading(view: TextView): Boolean {
            if (view.id == android.R.id.title) {
                return view.parent?.javaClass?.name?.endsWith(".PreferenceCategoryLayout") == true
            }
            if (view.javaClass.name == "com.xiaomi.miui.feedback.ui.widget.MarqueeView") return true
            if (view.id <= 0 || !view.javaClass.name.endsWith("ColorTransitionTextView")) return false
            return runCatching {
                view.resources.getResourceEntryName(view.id).startsWith("action_bar_title")
            }.getOrDefault(false)
        }

        private fun applyContrastText(
            view: View?, night: Boolean, homeSearch: Boolean = false, homeGlass: Boolean = false,
        ) {
            if (view == null) return
            if (view is TextView) {
                val color = view.currentTextColor
                val alpha = Color.alpha(color)
                if (!homeMode && (!view.isEnabled || alpha == 0)) return
                if (view.javaClass.name == "android.widget.Button" && view.id > 0 &&
                    runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull() == "btn_start_submit"
                ) return
                val searchText = if (homeMode) homeSearch else isSettingsSearchText(view)
                val red = Color.red(color)
                val green = Color.green(color)
                val blue = Color.blue(color)
                val luminance = (299 * red + 587 * green + 114 * blue) / 1000
                val saturationSpan = maxOf(red, green, blue) - minOf(red, green, blue)
                val neutralText = saturationSpan <= 64
                val extreme = if (night) {
                    red < 48 && green < 48 && blue < 48
                } else {
                    red > 220 && green > 220 && blue > 220
                }
                val insideGlass = if (homeMode) homeGlass else isInsideGlassSurface(view)
                // Only category captions and bar titles float on the wallpaper. A
                // group drawn by ItemDecoration isn't in glassSurfaceOriginals.
                if (!homeMode && !searchText && !insideGlass && neutralText && isWallpaperHeading(view)) {
                    val empty = view.shadowRadius == 0f && view.shadowDx == 0f &&
                        view.shadowDy == 0f && view.shadowColor == 0
                    val retint = contrastShadows[view] == !night && view.shadowColor == headingShadowColor(!night)
                    if (empty || retint) {
                        val density = view.resources.displayMetrics.density
                        view.setShadowLayer(1.5f * density, 0f, 0.25f * density, headingShadowColor(night))
                        contrastShadows[view] = night
                    }
                }
                val glassNeedsContrast = insideGlass && neutralText &&
                    if (night) luminance < 160 else luminance > 100
                // Section labels sit directly on the wallpaper and often use a
                // mid-gray system color. Glass subtitles get a separate, theme-aware
                // contrast adjustment so their hierarchy remains visible on gray tint.
                val wallpaperTextNeedsContrast = !insideGlass && neutralText &&
                    if (night) luminance < 132 else luminance > 112
                val faded = !homeMode && saturationSpan <= 32 && alpha in 96..209 &&
                    !view.textColors.isStateful
                if (searchText) {
                    if (!contrastOriginalColors.containsKey(view)) {
                        contrastOriginalColors[view] = view.textColors
                        contrastOriginalHints[view] = view.hintTextColors
                        contrastTextViews.add(view)
                    }
                    val searchColor = if (night) Color.rgb(232, 232, 238)
                    else Color.rgb(42, 44, 50)
                    if (color != searchColor) view.setTextColor(searchColor)
                    if (view.currentHintTextColor != searchColor) view.setHintTextColor(searchColor)
                } else if (extreme || wallpaperTextNeedsContrast || glassNeedsContrast || faded) {
                    if (!contrastOriginalColors.containsKey(view)) {
                        contrastOriginalColors[view] = view.textColors
                        contrastTextViews.add(view)
                    }
                    view.setTextColor(
                        when {
                            faded && !extreme && !wallpaperTextNeedsContrast && !glassNeedsContrast ->
                                Color.argb(224, red, green, blue)
                            night && extreme -> Color.WHITE
                            night && glassNeedsContrast -> Color.rgb(224, 224, 230)
                            night -> Color.rgb(232, 232, 238)
                            extreme -> Color.rgb(24, 24, 26)
                            glassNeedsContrast -> Color.rgb(72, 74, 80)
                            else -> Color.rgb(64, 66, 72)
                        }
                    )
                }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) applyContrastText(view.getChildAt(i), night)
            }
        }

        private fun isSettingsSearchText(view: View): Boolean {
            if (view.id == android.R.id.input) return true
            var current: View? = view
            repeat(6) {
                val node = current ?: return false
                val search = node.id != View.NO_ID && node.id != 0 && runCatching {
                    isSearchName(node.resources.getResourceEntryName(node.id))
                }.getOrDefault(false)
                if (search || node.javaClass.name.contains("SearchModeStubView") ||
                    node.javaClass.name.contains("SearchActionModeView")
                ) return true
                current = node.parent as? View
            }
            return false
        }

        private fun restoreEditorPanel() {
            editorGlass?.release()
            editorGlass = null
            panelDrawable?.let { it.alpha = panelOriginalAlpha }
            panelDrawable = null
            editorPanel = null
        }

        // Change only the MMS panel drawable. View.alpha would also fade the controls.
        private fun tintEditorPanel(panel: View) {
            val bg = panel.background
            if (panel !== editorPanel || bg !== panelDrawable) {
                restoreEditorPanel()
                editorPanel = panel
                if (bg == null) return
                panelDrawable = bg.mutate()
                panelOriginalAlpha = bg.alpha
            }
            val targetAlpha = 0
            if (bg != null && bg.alpha != targetAlpha) bg.alpha = targetAlpha
        }

        private fun adaptEditorPanel(activity: Activity, root: ViewGroup) {
            val id = resolveId(activity, "bottom_panel")
            val panel = if (id == 0) null else root.findViewById<View>(id)
            if (panel !is ViewGroup || (panel.javaClass.name != "com.android.mms.ui.BottomPanelView" &&
                    panel.findViewById<View>(resolveId(activity, "bottom_editor_panel")) == null)) {
                restoreEditorPanel()
                return
            }
            tintEditorPanel(panel)
            val row = panel.findViewById<View>(resolveId(activity, "bottom_editor_panel")) as? ViewGroup ?: return
            if (editorGlass?.row !== row || row.background !== editorGlass) {
                editorGlass?.release()
                editorGlass = MmsEditorGlass(row)
            }
        }

        private fun isMmsChatSession(activity: Activity): Boolean =
            activity.packageName == BackgroundContract.PACKAGE_MMS &&
                activity.getAdditionalInstanceField(MMS_CHAT_SESSION) === this

        fun clearMmsChatBackground(view: View) {
            if (view === editorPanel && media.isReady && !media.loadFailed) {
                tintEditorPanel(view)
                return
            }
            if (!media.isReady || media.loadFailed || mmsChatSurfaces[view] != true ||
                view.background == null) return
            clear(view)
        }

        private fun clearMmsChatSurfaces(activity: Activity, root: ViewGroup) {
            if (!media.isReady || media.loadFailed) return
            mmsChatSurfaces.clear()
            // These IDs are present in the supplied MMS 18.0.0.54 APK.
            // Walk upwards from the list to the layer host, not into list descendants.
            val names = arrayOf("msg_content", "history", "spring_back",
                "message_list", "message_list_animator")
            for (name in names) {
                val id = resolveId(activity, name)
                val target = if (id == 0) null else activity.findViewById<View>(id)
                if (target == null || !isAncestor(root, target)) continue
                var node: View? = target
                while (node != null) {
                    val current = node
                    if (current === media) break
                    mmsChatSurfaces[current] = true
                    if (current.background != null) clear(current)
                    if (current === root) break
                    node = current.parent as? View
                }
            }
            adaptEditorPanel(activity, root)
            val list = root.findViewById<View>(resolveId(activity, "message_list")) as? ViewGroup
            if (list !== bubbles?.list) {
                bubbles?.release()
                bubbles = list?.let { MmsBubbleGlass(it) }
            }
            if (!mmsChatReported && mmsChatSurfaces.isNotEmpty()) {
                mmsChatReported = true
                HookRuntime.log("[HyperBackground] MMS18 chat ready; surfaces=" +
                    mmsChatSurfaces.size + "; editorAlpha=" + panelDrawable?.alpha + "; native padding retained")
            }
        }

        fun pauseMmsChatRescan() {
            removeLayoutRescan()
        }

        fun clear(view: View?) {
            if (view == null || view === media) return
            if (!clearedViews.contains(view)) {
                clearedViews.add(view)
                originalBackgrounds.add(view.background)
            }
            if (view.background != null) view.background = null
        }

        fun attach(activity: Activity, root: ViewGroup, home: Boolean, transparentTopBar: Boolean) {
            observedRoot = root
            observedActivity = activity
            homeMode = home
            this.transparentTopBar = transparentTopBar
            if (transparentTopBar) prepareTransparentStatusBar(activity)
            refresh(activity, home)
        }

        fun refresh(activity: Activity, home: Boolean) {
            val root = observedRoot
            if (home || root == null) return
            if (isMmsChatSession(activity)) {
                clearMmsChatSurfaces(activity, root)
                observedActivity = activity
                rescanDeadline = SystemClock.uptimeMillis() + RESCAN_WINDOW_MS
                if (layoutListener == null) installLayoutRescan(root)
                return
            }
            if (activity.packageName == BackgroundContract.PACKAGE_SETTINGS ||
                !layoutCleanupAllowedFor(activity.packageName)) {
                removeLayoutRescan()
                return
            }
            sampledColors.clear()
            clearPageSurfaces(activity, root, root, 0)
            if (transparentTopBar) clearActionBarSurfaces(activity, root, 0)
            observedActivity = activity
            rescanDeadline = SystemClock.uptimeMillis() + RESCAN_WINDOW_MS
            if (layoutListener == null) installLayoutRescan(root)
        }

        private fun installLayoutRescan(root: ViewGroup) {
            val observer = root.viewTreeObserver
            if (!observer.isAlive) return
            val listener = ViewTreeObserver.OnGlobalLayoutListener {
                val observed = observedRoot
                val activity = observedActivity
                if (observed == null || activity == null || activity.isFinishing || activity.isDestroyed ||
                    (!isMmsChatSession(activity) &&
                        !layoutCleanupAllowedFor(activity.packageName))) {
                    removeLayoutRescan()
                    return@OnGlobalLayoutListener
                }
                val now = SystemClock.uptimeMillis()
                if (isMmsChatSession(activity) && now > rescanDeadline) {
                    removeLayoutRescan()
                    return@OnGlobalLayoutListener
                }
                if (now - lastRescanAt < 200L) return@OnGlobalLayoutListener
                lastRescanAt = now
                if (isMmsChatSession(activity)) {
                    clearMmsChatSurfaces(activity, observed)
                } else {
                    sampledColors.clear()
                    clearPageSurfaces(activity, observed, observed, 0)
                    if (transparentTopBar) clearActionBarSurfaces(activity, observed, 0)
                    if (now > rescanDeadline) removeLayoutRescan()
                }
            }
            layoutListener = listener
            observer.addOnGlobalLayoutListener(listener)
        }

        private fun removeLayoutRescan() {
            val listener = layoutListener ?: return
            val observer = observedRoot?.viewTreeObserver
            if (observer != null && observer.isAlive) observer.removeOnGlobalLayoutListener(listener)
            layoutListener = null
        }

        fun detach() {
            removeLayoutRescan()
            bubbles?.release()
            bubbles = null
            restoreEditorPanel()
            mmsChatSurfaces.clear()
            observedRoot = null
            observedActivity = null
        }

        fun restore() {
            for (i in clearedImages.indices) {
                try {
                    clearedImages[i].setImageDrawable(originalImages[i])
                } catch (_: Throwable) {
                }
            }
            clearedImages.clear()
            originalImages.clear()
            for (i in clearedViews.indices) {
                try {
                    clearedViews[i].background = originalBackgrounds[i]
                } catch (_: Throwable) {
                }
            }
            clearedViews.clear()
            originalBackgrounds.clear()
            for (state in actionBarSurfaces) {
                try {
                    state.view.callMethod("setPrimaryBackground", state.primaryBackground)
                } catch (_: Throwable) {
                }
            }
            actionBarSurfaces.clear()
            val window = statusBarWindow
            if (statusBarColorSaved && window != null) {
                try {
                    window.statusBarColor = originalStatusBarColor
                } catch (_: Throwable) {
                }
            }
            statusBarWindow = null
            statusBarColorSaved = false
        }

        private fun prepareTransparentStatusBar(activity: Activity) {
            try {
                val window: Window = activity.window ?: return
                if (!statusBarColorSaved) {
                    statusBarWindow = window
                    originalStatusBarColor = window.statusBarColor
                    statusBarColorSaved = true
                }
                window.statusBarColor = Color.TRANSPARENT
            } catch (_: Throwable) {
            }
        }

        private fun clearActionBarSurfaces(activity: Activity, view: View?, depth: Int) {
            if (view == null || view === media || depth > 8) return
            val idName = BackgroundApplier.resourceEntryName(activity, view)
            val cls = view.javaClass.name.lowercase()

            val actionBarView = containsAny(
                idName,
                "action_bar_overlay_layout", "action_bar_container", "action_bar", "app_bar",
                "collapsing_toolbar", "support_action_bar")
                || cls.contains("actionbaroverlaylayout")
                || cls.contains("actionbarmovablelayout")
                || cls.contains("actionbarcontainer")
                || cls.contains("appbarlayout")
                || cls.contains("collapsingtoolbarlayout")
            if (actionBarView) {
                clear(view)
                clearMiuixPrimaryBackground(view, cls)
            }

            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    clearActionBarSurfaces(activity, view.getChildAt(i), depth + 1)
                }
            }
        }

        private fun clearMiuixPrimaryBackground(view: View, className: String) {
            if (!className.contains("actionbarcontainer")) return
            var saved: ActionBarSurface? = null
            for (state in actionBarSurfaces) {
                if (state.view === view) {
                    saved = state
                    break
                }
            }
            try {
                val current = view.callMethod("getPrimaryBackground")
                if (saved == null) {
                    saved = ActionBarSurface(view, current as? Drawable)
                    actionBarSurfaces.add(saved)
                }
                if (current != null) view.callMethod("setPrimaryBackground", null)
            } catch (_: Throwable) {
            }
        }

        private fun clearPageSurfaces(activity: Activity, view: View?, root: View, depth: Int) {
            if (view == null || view === media ||
                view.getAdditionalInstanceField(DialpadBackdropView.OWNED_VIEW_FIELD) == true ||
                activity.packageName == BackgroundContract.PACKAGE_PHONE && isTransientPopup(view)) return
            if (activity.packageName == BackgroundContract.PACKAGE_MMS) {
                val idName = resourceEntryName(activity, view.id)
                if (idName == "message_list" || idName == "message_list_animator" ||
                    idName == "bottom_panel") return
            }
            if (view.visibility != View.VISIBLE) return
            if (view is ImageView && isPageImage(activity, view, root)) clearPageImage(view)
            if (isPageSurface(activity, view, root, depth)) clear(view)
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    clearPageSurfaces(activity, view.getChildAt(i), root, depth + 1)
                }
            }
        }

        private fun isPageImage(activity: Activity, view: ImageView, root: View): Boolean {
            if (view.drawable == null) return false
            val width = maxOf(root.width, activity.resources.displayMetrics.widthPixels)
            val height = maxOf(root.height, activity.resources.displayMetrics.heightPixels)
            if (view.width < width * 0.72f || view.height < height * 0.32f) return false
            val name = resourceEntryName(activity, view.id)
            return containsAny(name, "background", "wallpaper", "backdrop", "mask", "surface") ||
                (view.width >= width * 0.90f && view.height >= height * 0.62f)
        }

        private fun clearPageImage(view: ImageView) {
            if (!clearedImages.contains(view)) {
                clearedImages.add(view)
                originalImages.add(view.drawable)
            }
            view.setImageDrawable(null)
        }

        private fun isPageSurface(activity: Activity, view: View, root: View, depth: Int): Boolean {
            if (view === root) return true
            val bg = view.background ?: return false
            // Large secondary cards are not page backgrounds. A later layout cleanup
            // must not erase their outline or fallback tint.
            if (readabilityActive && styleStamps[view] === bg) return false
            val rootWidth = maxOf(root.width, activity.resources.displayMetrics.widthPixels)
            val rootHeight = maxOf(root.height, activity.resources.displayMetrics.heightPixels)
            val width = view.width
            val height = view.height
            val large = width >= (rootWidth * 0.72f).toInt() && height >= (rootHeight * 0.32f).toInt()
            val idName = resourceEntryName(activity, view.id)
            val pkg = activity.packageName

            // The Display page owns the light/dark preview cards. Keep their native
            // surfaces so the dark-mode selector is still visible before the glass pass.
            if (containsAny(idName, "light_mode", "dark_mode")) return false

            if ("com.milink.service" == pkg
                && view is ViewGroup
                && width >= (rootWidth * 0.965f).toInt()
                && height >= (rootHeight * 0.05f).toInt()
                && !containsAny(idName, "card", "button", "switch", "checkbox", "icon", "image", "banner")
            ) return true

            if (isCardView(view)) return false
            val externalSettingsPage = BackgroundContract.PACKAGE_PHONE == pkg
                || BackgroundContract.PACKAGE_ACCOUNT == pkg
                || BackgroundContract.PACKAGE_THEME_MANAGER == pkg
                || BackgroundContract.PACKAGE_SECURITY_CENTER == pkg
                || BackgroundContract.PACKAGE_SECURITY_CENTER_POWER == pkg
                || BackgroundContract.PACKAGE_POWER_KEEPER == pkg
                || BackgroundContract.PACKAGE_MI_SETTINGS == pkg
            if (externalSettingsPage
                && view is ViewGroup
                && depth <= 8
                && width >= (rootWidth * 0.94f).toInt()
                && height >= (rootHeight * 0.15f).toInt()
                && !containsAny(idName, "card", "button", "switch", "checkbox", "icon", "image", "banner")
            ) return true

            if (externalSettingsPage
                && width >= (rootWidth * 0.5f).toInt()
                && height >= (rootHeight * 0.05f).toInt()
                && isOpaqueNeutralColorDrawable(bg)
            ) return true

            if (!large) return false

            // A large ImageView with a neutral opaque background is a valid surface;
            // clear only its background, never its image drawable.
            if (view is ImageView) return isOpaqueNeutralColorDrawable(bg)

            val cls = view.javaClass.name.lowercase()
            if (containsAny(idName, "card", "button", "switch", "checkbox", "icon", "avatar", "image", "banner", "header_card")) return false
            if (containsAny(cls, "cardview", "button", "switch", "checkbox")) return false

            if (containsAny(idName,
                    "content", "container", "recycler", "list", "prefs", "preference",
                    "nestedheader", "scroll", "fragment", "root", "main", "area", "panel")) return true
            if (containsAny(cls,
                    "recyclerview", "nestedscrollview", "scrollview", "listview",
                    "coordinatorlayout", "fragmentcontainerview", "viewpager")) return true

            return view is ViewGroup
                && width >= (rootWidth * 0.90f).toInt()
                && height >= (rootHeight * 0.62f).toInt()
        }

        private fun resourceEntryName(activity: Activity, id: Int): String {
            if (id == View.NO_ID || id == 0) return ""
            return try {
                activity.resources.getResourceEntryName(id).lowercase()
            } catch (_: Throwable) {
                ""
            }
        }

        private fun containsAny(value: String?, vararg needles: String): Boolean {
            if (value.isNullOrEmpty()) return false
            for (needle in needles) if (value.contains(needle)) return true
            return false
        }

        // 沿继承链识别 androidx CardView（含各厂商子类，如 com.miui.support.cardview.CardView），
        // 不直接引用 androidx.cardview，避免为一个判断引入编译期依赖。
        private fun isCardView(view: View): Boolean {
            var type: Class<*>? = view.javaClass
            while (type != null) {
                if ("androidx.cardview.widget.CardView" == type.name) return true
                type = type.superclass
            }
            return false
        }

        // Sample a copy so the live drawable bounds are not changed.
        private fun isOpaqueNeutralColorDrawable(bg: Drawable?): Boolean {
            if (bg == null) return false
            if (bg is ColorDrawable) return isOpaqueNeutral(bg.color)
            val state = bg.constantState
            val cached = if (state == null) null else sampledColors[state]
            val color = if (cached != null) cached else {
                val sampled = sampleDrawableColor(bg) ?: return false
                if (state != null) sampledColors[state] = sampled
                sampled
            }
            return isOpaqueNeutral(color)
        }

        private fun sampleDrawableColor(bg: Drawable): Int? {
            return try {
                val copy = (bg.constantState ?: return null).newDrawable().mutate()
                val bmp = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                copy.setBounds(0, 0, 1, 1)
                copy.draw(Canvas(bmp))
                val color = bmp.getPixel(0, 0)
                bmp.recycle()
                color
            } catch (_: Throwable) {
                null
            }
        }

        private fun isOpaqueNeutral(color: Int): Boolean {
            if (Color.alpha(color) != 255) return false
            val r = Color.red(color)
            val g = Color.green(color)
            val b = Color.blue(color)
            val max = maxOf(r, maxOf(g, b))
            val min = minOf(r, minOf(g, b))
            return max - min <= 24
        }
    }

    private class ActionBarSurface(val view: View, val primaryBackground: Drawable?)

    private class DeviceSession(
        val backgroundView: View,
        val originalVisibility: Int,
        val media: BackgroundMediaView,
    )
}



