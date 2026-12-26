package com.ciallo.hyperbackground.diagnostics

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 只导出结构化事件。禁止把未识别的消息、堆栈、文件名或异常正文写进诊断包。 */
internal object DiagnosticLog {
    val targets = linkedMapOf(
        "com.android.settings" to "系统设置", "com.android.phone" to "移动网络",
        "com.milink.service" to "设备互联", "com.miui.securitycenter" to "安全中心",
        "com.miui.powerkeeper" to "电量和性能",
        "com.miui.bugreport" to "问题反馈", "com.miui.greenguard" to "未成年人模式",
        "com.xiaomi.misettings" to "其他设置", "com.miui.home" to "桌面设置",
        "com.android.thememanager" to "主题", "com.xiaomi.account" to "小米账号",
        "com.android.systemui" to "系统界面", "miui.systemui.plugin" to "系统界面插件",
        "com.android.mms" to "短信", "com.android.contacts" to "联系人",
        "com.android.deskclock" to "时钟",
        "com.android.fileexplorer" to "文件管理", "com.android.providers.downloads.ui" to "下载管理",
        "com.android.quicksearchbox" to "搜索", "com.android.updater" to "系统更新",
        "com.duokan.phone.remotecontroller" to "遥控器", "com.miui.aod" to "息屏显示",
        "com.miui.calculator" to "计算器", "com.miui.cloudservice" to "云服务",
        "com.miui.notes" to "笔记", "com.miui.securitycore" to "安全服务",
        "com.android.soundrecorder" to "录音机", "com.miui.audiomonitor" to "声音监测",
        "com.miui.backup" to "备份", "com.miui.huanji" to "换机",
        "com.miui.cloudbackup" to "云备份", "com.miui.misound" to "音效",
        "com.ciallo.hyperbackground" to "HyperBG"
    )
    // 点分进程名只能精确匹配，不能按前缀推断归属，也不能当作独立作用域。
    private val aliases = mapOf(
        "com.milink.runtime" to "com.milink.service",
        "com.miui.securitycenter.power" to "com.miui.securitycenter",
        "com.miui.securitycenter.remote" to "com.miui.securitycenter",
        "com.miui.securitycenter.cache" to "com.miui.securitycenter",
        "com.miui.securitycore.remote" to "com.miui.securitycore"
    )
    fun owner(process: String): String? = aliases[process] ?: process.substringBefore(':').takeIf { it in targets }

    fun safeProcess(process: String): String? {
        val pkg = owner(process) ?: return null
        return when (process.substringAfter(':', "")) {
            "", "ui", "remote", "power", "widgetProvider", "service" -> process
            else -> "$pkg:other"
        }
    }

    fun targetState(state: Any?): String = when (state) {
        is Enum<*> -> state.name
        is Number -> state.toInt().toString()
        else -> "未知"
    }

    val tags = setOf("HyperBackground", "HyperBackgroundCards", "HyperBackgroundBars",
        "HyperBackgroundTopBar", "HyperBackgroundSearch", "HyperBGSignal", "HyperBGIsland",
        "HyperBGRefresh", "HyperChangerSettingsAppearance", "HyperChangerSettings",
        "HyperChangerMyDevice", "HyperBGReference", "AndroidRuntime")

    private val frameworkLine = Regex(
        """\[\s*(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3,6})\s+\d+:\s*(\d+):\s*\d+\s+([VDIWEF])/LSPosedFramework\s*]\s+\(([\w.:]+)\)\[com\.ciallo\.hyperbackground,(\w+),[^]]+]\s*(.*)"""
    )
    private val appLine = Regex("""(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})\s+([VDIWEF])/(\w+)\s*\(\s*(\d+)\):\s*(.*)""")
    private val injected = Regex("""^Injected package=([\w.:]+) version=(\d{1,3}(?:\.\d{1,4}){1,3})(?![\d.])""")
    private val page = Regex("""(?:com\.(?:android|miui|milink|xiaomi|duokan|hyper|ciallo)|android|miui|miuix)\.[a-zA-Z0-9_.$]{1,155}""")
    private val exception = Regex("""\b(?:ClassNotFoundException|NoSuchMethodException|NoSuchFieldException|NoClassDefFoundError|NoSuchMethodError|NoSuchFieldError|IllegalAccessException|IllegalAccessError|IllegalArgumentException|IllegalStateException|UnsupportedOperationException|NullPointerException|ClassCastException|SecurityException|InvocationTargetException|OutOfMemoryError|IOException|FileNotFoundException|RemoteException|DeadObjectException|ExceptionInInitializerError|VerifyError|LinkageError)\b""")
    private val longDigits = Regex("""\d{5}""")
    private val reasons = setOf("HOME_CHANNEL", "GLASS_OFF", "WALLPAPER_OFF", "APP_DISABLED",
        "COMPONENT_OFF", "TRANSIENT", "DEVICE_PAGE", "PAGE_FILTER", "DEDICATED_CHANNEL")
    private val warningSites = mapOf(
        "Dynamic floating bar hook unavailable" to "FLOATING_BAR",
        "Dynamic layout-complete hook unavailable" to "LAYOUT_COMPLETE",
        "Dynamic ItemDecoration discovery unavailable" to "ITEM_DECORATION",
        "ActionButtonFloatingState unavailable; keeping native button state" to "NATIVE_BUTTONS",
        "Action bar mask is ambiguous; leaving native bar intact" to "NATIVE_MASK",
        "PopupView hook unavailable" to "PopupView",
        "MIUIX drop-down popup hook unavailable" to "MIUIX_DROP_DOWN",
        "HyperPopupWindow hook unavailable" to "HyperPopupWindow",
        "DialogParentPanel2 hook unavailable" to "DialogParentPanel2",
        "MIUIX list popup hook unavailable" to "MIUIX_LIST",
        "Dynamic popup material hook unavailable" to "POPUP_MATERIAL",
        "Popup background unavailable" to "POPUP_BACKGROUND",
        "Drop-down glass outline unavailable" to "DROP_DOWN_OUTLINE",
        "Could not hook PopupWindow.showAtLocation" to "PopupWindow.showAtLocation",
        "Could not hook PopupWindow.showAsDropDown" to "PopupWindow.showAsDropDown"
    )
    private val installedSites = mapOf(
        "Installed PopupView compatibility" to "POPUP_VIEW_COMPAT",
        "Installed MIUIX drop-down popup compatibility" to "MIUIX_DROP_DOWN_COMPAT",
        "Installed HyperPopupWindow compatibility" to "HYPER_POPUP_COMPAT",
        "Installed floating bar compatibility" to "FLOATING_BAR_COMPAT",
        "Installed search material compatibility" to "SEARCH_COMPAT",
        "Installed search material native" to "SEARCH_NATIVE",
        "Installed search owner fallback" to "SEARCH_OWNER_FALLBACK",
        "Installed top bar compatibility" to "TOP_BAR_COMPAT"
    )

    private data class Row(val time: String, val pid: String, val process: String,
        val level: String, val tag: String, val event: String, val detail: String)

    fun events(lines: Sequence<String>, framework: Boolean): List<String> {
        val rows = mutableListOf<Row>()
        for (line in lines) {
            if (line.length !in 20..1024) continue
            val time: String
            val pid: String
            val process: String
            val level: String
            val tag: String
            val message: String
            if (framework) {
                val g = frameworkLine.matchEntire(line)?.groupValues ?: continue
                val pkg = owner(g[4]) ?: continue
                process = safeProcess(g[4]) ?: continue
                time = g[1]
                pid = g[2]
                level = g[3]
                tag = g[5]
                message = g[6].removePrefix("[HyperBackground] ").removePrefix("$pkg ").removePrefix("$process ")
            } else {
                val g = appLine.matchEntire(line)?.groupValues ?: continue
                time = g[1]
                pid = g[4]
                process = "com.ciallo.hyperbackground"
                level = g[2]
                tag = g[3]
                message = g[5]
            }
            if (tag !in tags || pid.length > 7) continue
            var detail = ""
            val event = when {
                message.startsWith("Injected package=") -> {
                    val match = injected.find(message)?.groupValues ?: continue
                    if (owner(match[1]) != owner(process)) continue
                    detail = match[2]
                    "INJECTED"
                }
                message.startsWith("skip ") || message.startsWith("applied host=") -> {
                    val skipped = message.startsWith("skip ")
                    val name = if (skipped) message.removePrefix("skip ").substringBefore(" reason=")
                        else message.substringAfter(" activity=", "")
                    if (page.matches(name) && !longDigits.containsMatchIn(name)) {
                        val reason = message.substringAfter(" reason=", "")
                        detail = if (skipped && reason in reasons) "$name reason=$reason" else name
                    }
                    if (skipped) "SKIP" else "APPLIED"
                }
                message.startsWith("source-missing") -> "MISSING_SOURCE"
                message.startsWith("Xposed service bound") -> "SERVICE_BOUND"
                message.startsWith("Dynamic search material hook unavailable") -> "SEARCH_UNAVAILABLE"
                message.startsWith("Dynamic action bar unavailable") -> "BAR_UNAVAILABLE"
                message.startsWith("Native top bar: primary-only") -> {
                    detail = "PRIMARY_ONLY"
                    "NATIVE_BAR"
                }
                message.startsWith("Native popup: primary-only") -> {
                    detail = "PRIMARY_ONLY"
                    "NATIVE_POPUP"
                }
                message.startsWith("Could not hook") -> "HOOK_FAILED"
                message.contains("unavailable", true) -> "UNAVAILABLE"
                message.contains("failed", true) -> "FAILED"
                message.startsWith("FATAL EXCEPTION") -> "CRASH"
                message.startsWith("Installed ") || message.contains(" installed ") -> {
                    detail = installedSites.entries.firstOrNull { message.startsWith(it.key) }?.value.orEmpty()
                    "HOOK_INSTALLED"
                }
                level == "E" || level == "F" -> "ERROR"
                level == "W" -> "WARNING"
                else -> continue
            }
            if (detail.isEmpty() && event != "SKIP" && event != "APPLIED") {
                val site = warningSites[message.substringBefore(':')]
                detail = listOfNotNull(site, exception.find(message)?.value).joinToString(" ")
            }
            rows.add(Row(time, pid, process, level, tag, event, detail))
        }
        // modules 与 verbose 会重复记录同一事件；先按采集时间归并，不能按文件顺序套用新版。
        if (framework) rows.sortBy { it.time }
        val versions = mutableMapOf<Pair<String,String>, String>()
        val seen = mutableMapOf<Row, Long>()
        val output = mutableListOf<String>()
        if (rows.isEmpty()) return emptyList()
        val timestamps = DiagnosticTimes.parse(Array(rows.size) { rows[it].time }, framework)
        for ((index, row) in rows.withIndex()) {
            val (time, pid, process, level, tag, event, detail) = row
            val ms = timestamps[index]
            if (ms == Long.MIN_VALUE) continue
            val key = process to pid
            val version = if (event == "INJECTED") null else versions[key]
            val info = if (version == null) detail else (detail + " v=" + version).trimStart()
            val signature = row.copy(time = "", detail = info)
            val previous = seen[signature]
            if (previous != null && ms - previous in 0L..2L) continue
            seen[signature] = ms
            if (event == "INJECTED") versions[key] = detail
            output.add("$time\t$pid\t$process\t$level\t$tag\t$event\t$info")
        }
        return output.takeLast(300)
    }

    // 只用日志里已确认的注入版本。截断后 INJECTED 可能不在表内，但版本标记仍可用。
    fun injectionHistory(rows: List<String>): List<String> {
        val history = linkedMapOf<String, MutableSet<String>>()
        val number = Regex("""\d{1,3}(?:\.\d{1,4}){1,3}""")
        for (row in rows) {
            val fields = row.split('\t')
            if (fields.size != 7) continue
            val pid = fields[1].toIntOrNull() ?: continue
            val process = safeProcess(fields[2]) ?: continue
            val name = targets[owner(process) ?: continue] ?: continue
            val version = if (fields[5] == "INJECTED") fields[6] else fields[6].substringAfterLast("v=", "")
            if (!number.matches(version)) continue
            history.getOrPut("$name $process pid=$pid") { linkedSetOf() }.add(version)
        }
        return history.map { (key, values) -> "$key  ${values.joinToString("、")}" }
    }

    fun writeZip(out: OutputStream, summary: String, hooks: List<String>, logcat: List<String>) {
        ZipOutputStream(out.buffered()).use { zip ->
            fun add(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            val header = "time\tpid\tprocess\tlevel\ttag\tevent\tdetail\n"
            add("summary.txt", summary)
            add("hooks.tsv", header + hooks.joinToString("\n"))
            add("logcat.tsv", header + logcat.joinToString("\n"))
        }
    }
}
