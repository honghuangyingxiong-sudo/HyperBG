package com.ciallo.hyperbackground.diagnostics

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import com.ciallo.hyperbackground.BackgroundContract as C
import com.ciallo.hyperbackground.BuildConfig
import com.ciallo.hyperbackground.HyperBackgroundApp
import com.ciallo.hyperbackground.appearance.*
import java.io.File

/** 仅在手动导出时读取白名单字段。远端值代表同步结果，不能证明目标进程已应用。 */
internal object DiagnosticSnapshot {
    private val components = mapOf(
        ComponentKeys.GROUP_CARD to "分组卡片", ComponentKeys.STANDALONE_CARD to "独立卡片",
        ComponentKeys.POPUP to "弹窗", ComponentKeys.SEARCH to "搜索栏",
        ComponentKeys.FLOATING_BAR to "悬浮栏", ComponentKeys.TOP_BAR_BUTTON to "顶栏按钮",
        ComponentKeys.GLOBAL_WALLPAPER to "全局壁纸", ComponentKeys.LAYOUT_CLEANUP to "布局清理"
    )

    private fun version(raw: String?) =
        Regex("""(?<!\d)\d{1,2}(?:\.\d{1,4}){0,3}(?!\d)""").find(raw.orEmpty())?.value ?: "未知"

    private fun Boolean?.label(yes: String, no: String) = when (this) {
        true -> yes
        false -> no
        null -> "未知"
    }

    private fun SharedPreferences?.disabled(pkg: String): String = runCatching {
        val prefs = this ?: return@runCatching "未知"
        val disabled = prefs.getStringSet(KEY_APP_COMPONENT_DISABLED, emptySet()).orEmpty()
        buildList {
            if (pkg in prefs.getStringSet(KEY_APP_SCOPE_DISABLED, emptySet()).orEmpty()) add("整包")
            for ((id, name) in components) if (ComponentKeys.encode(id, pkg) in disabled) add(name)
        }.joinToString("、").ifEmpty { "无" }
    }.getOrDefault("未知")

    fun collect(context: Context): String = buildString {
        val theme = when (Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) {
            Configuration.UI_MODE_NIGHT_YES -> "深色"
            Configuration.UI_MODE_NIGHT_NO -> "浅色"
            else -> "未知"
        }
        val os = runCatching { Regex("""\d{1,2}(?:\.\d{1,3}){2,3}""").find(detectedOsLabel)?.value }.getOrNull()
        appendLine("HyperBG ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("Android ${version(Build.VERSION.RELEASE)} / SDK ${Build.VERSION.SDK_INT} / HyperOS ${os ?: "未知"} / $theme")
        val service = HyperBackgroundApp.xposedService
        val api = runCatching { service?.getApiVersion() }.getOrNull()
        if (service == null) {
            appendLine("XposedService 未连接。请确认框架已启用 HyperBG，重新打开模块后再导出。")
        } else {
            val name = when (runCatching { service.getFrameworkName() }.getOrNull()) {
                "LSPosed" -> "LSPosed"
                "Xposed" -> "Xposed"
                "Vector" -> "Vector"
                else -> "其他或未知框架"
            }
            val fw = version(runCatching { service.getFrameworkVersion() }.getOrNull())
            appendLine("XposedService 已连接 / $name $fw / API ${api ?: "未知"}")
        }

        val scope = runCatching { service?.getScope()?.toSet() }.getOrNull()
        val local = runCatching { context.getSharedPreferences(SETTINGS_APPEARANCE_PREFERENCES, Context.MODE_PRIVATE) }.getOrNull()
        val remote = runCatching { service?.getRemotePreferences(SETTINGS_APPEARANCE_PREFERENCES) }.getOrNull()
        appendLine("\n【外观开关】本地 / 框架远端，未配置按默认值")
        var mismatch = false
        fun compare(name: String, a: String, b: String) {
            val diff = a != b && a != "未知" && b != "未知"
            if (diff) mismatch = true
            appendLine("$name  $a / $b${if (diff) "  [不同]" else ""}")
        }
        fun toggle(name: String, key: String, default: Boolean = false) {
            fun read(p: SharedPreferences?) = runCatching { p?.getBoolean(key, default) }.getOrNull().label("开", "关")
            compare(name, read(local), read(remote))
        }
        toggle("设置玻璃总开关", KEY_SETTINGS_MENU_GLASS_ENABLED)
        toggle("自定义卡片", KEY_CUSTOM_CARD_ENABLED)
        fun material(p: SharedPreferences?) = when (runCatching { p?.getInt(KEY_CARD_BACKGROUND_MODE, CARD_BACKGROUND_COLOR) }.getOrNull()) {
            CARD_BACKGROUND_COLOR -> "纯色"
            CARD_BACKGROUND_FROST -> "磨砂"
            CARD_BACKGROUND_SOFT_GLASS -> "柔光玻璃"
            else -> "未知"
        }
        compare("卡片材质", material(local), material(remote))
        for ((id, name) in components) {
            toggle(name, "component_$id", id != ComponentKeys.TOP_BAR_BUTTON && id != ComponentKeys.LAYOUT_CLEANUP)
        }
        if (runCatching { remote?.contains("initialized") }.getOrNull() == false) {
            appendLine("远端尚无外观初始化标记，请检查配置同步。")
        } else if (runCatching { remote?.getBoolean(KEY_SETTINGS_MENU_GLASS_ENABLED, false) }.getOrNull() == false) {
            appendLine("远端设置玻璃已关闭，设置二级页的全局背景也会跳过，设置主页背景单独加载。")
        } else if (runCatching { remote?.getBoolean(KEY_CUSTOM_CARD_ENABLED, false) }.getOrNull() == false) {
            appendLine("远端自定义卡片已关闭。如需动态卡片材质，请开启该项。")
        }
        appendLine("\n【框架作用域】各应用禁用项为本地 / 远端")
        for ((pkg, name) in DiagnosticLog.targets) {
            val included = scope?.contains(pkg)
            compare("$name ($pkg) 作用域${included.label("已选", "未选")}，禁用", local.disabled(pkg), remote.disabled(pkg))
        }
        if (scope != null && C.PACKAGE_SETTINGS !in scope) appendLine("系统设置未勾选，请在框架中检查设置作用域。")
        if (mismatch) appendLine("本地与远端不同，请检查框架连接并重新同步配置。")

        appendLine("\n【背景】导出时的文件存在状态与配置，不读取媒体内容")
        val files = runCatching { service?.listRemoteFiles()?.toSet() }.getOrNull()
        val bg = runCatching { service?.getRemotePreferences(C.PREFS) }.getOrNull()
        for (slot in listOf(C.HOME, C.GLOBAL)) {
            val random = runCatching {
                bg?.let {
                    it.getBoolean(C.UI_RANDOM_BG_ENABLED, false) &&
                        slot in it.getStringSet(C.UI_RANDOM_BG_SLOTS, emptySet()).orEmpty() &&
                        it.getLong(C.RANDOM_SIZE_PREFIX + slot, -1L) >= 0
                }
            }.getOrNull()
            val configured = runCatching {
                if (bg == null || random == null) null else random || bg.getLong(C.SIZE_PREFIX + slot, -1L) >= 0
            }.getOrNull()
            fun check(r: Boolean): String {
                val suffix = if (r) ".random.bin" else ".bin"
                val here = runCatching { File(context.filesDir, "backgrounds/$slot$suffix").isFile }.getOrNull()
                val there = files?.contains(C.remoteMediaName(slot, r))
                return "${here.label("有", "无")}/${there.label("有", "无")}"
            }
            appendLine("$slot 本地/远端  手动 ${check(false)}  随机 ${check(true)}  远端配置 ${configured.label(random.label("随机", "手动"), "无")}")
            if (configured == true && random != null && files != null && C.remoteMediaName(slot, random) !in files) {
                appendLine("$slot 远端已配置但缺少对应文件，请重新选择或同步背景。")
            }
        }

        val oldHome = runCatching { local?.getBoolean("home_enabled", false) }.getOrNull()
        val oldFile = runCatching { File(context.filesDir, "settings_appearance/home.bin").isFile }.getOrNull()
        appendLine("旧版主页独立来源  开关 ${oldHome.label("开", "关")}  本地文件 ${oldFile.label("有", "无")}")

        appendLine("\n【导出时框架报告的运行目标】未列出不代表未启用")
        if (service == null || api == null || api < 102) {
            appendLine("当前框架连接或 API 不可用，无法查询。")
        } else {
            val running = runCatching {
                service.getRunningTargets().mapNotNull { target ->
                    val process = DiagnosticLog.safeProcess(target.getProcessName()) ?: return@mapNotNull null
                    val pkg = DiagnosticLog.owner(process) ?: return@mapNotNull null
                    val name = DiagnosticLog.targets[pkg] ?: return@mapNotNull null
                    val code = target.getLoadedVersionCode().toLong()
                    val state = DiagnosticLog.targetState(target.getState())
                    val note = if (code in 1L until BuildConfig.VERSION_CODE.toLong()) " [旧版，需重新加载该进程]" else ""
                    "$name $process pid=${target.getPid()} 状态=$state 加载版本=${if (code > 0) code else "未知"}$note"
                }.distinct().sorted()
            }.getOrNull()
            appendLine(running?.joinToString("\n")?.ifEmpty { "未报告白名单内的目标。" } ?: "框架查询失败，无法确认已加载版本。")
        }
    }
}
