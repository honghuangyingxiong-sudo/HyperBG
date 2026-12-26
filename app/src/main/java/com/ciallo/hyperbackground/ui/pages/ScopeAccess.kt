package com.ciallo.hyperbackground.ui.pages

import android.content.Context
import android.os.Process
import com.ciallo.hyperbackground.BuildConfig
import com.ciallo.hyperbackground.appearance.KEY_APP_SCOPE_DISABLED
import com.ciallo.hyperbackground.appearance.SETTINGS_APPEARANCE_PREFERENCES
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import com.ciallo.hyperbackground.HyperBackgroundApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 读取 LSPosed 当前为该模块启用的作用域包名。
 *
 * 作用域由框架侧持有，只能通过 service 查询；service 未绑定（模块未激活）或调用失败时返回空列表，
 * 不以安装包的推荐名单代替用户的实际选择。
 */
internal suspend fun readScopePackages(): List<String> {
    val service = HyperBackgroundApp.xposedService ?: return emptyList()
    return withContext(Dispatchers.IO) {
        runCatching { service.getScope() }.getOrNull().orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }
}

// No root or polling on list open. Never use the APK's suggested scopes as a fallback.
internal fun runningScopes(context: Context): List<ScopeProcess>? = runCatching {
    val service = checkNotNull(HyperBackgroundApp.xposedService)
    check(service.getApiVersion() >= 102)
    val local = context.getSharedPreferences(SETTINGS_APPEARANCE_PREFERENCES, Context.MODE_PRIVATE)
    val remote = service.getRemotePreferences(SETTINGS_APPEARANCE_PREFERENCES)
    val disabled = local.getStringSet(KEY_APP_SCOPE_DISABLED, emptySet()).orEmpty() +
        remote.getStringSet(KEY_APP_SCOPE_DISABLED, emptySet()).orEmpty()
    val scope = service.getScope().toSet()
    val reported = service.getRunningTargets().map {
        ScopeProcess(it.getProcessName(), it.getPid(), it.getUid(), it.getLoadedVersionCode(), it.getState().name)
    }
    scopeCandidates(reported, scope, disabled, Process.myUid() / 100000, BuildConfig.VERSION_CODE.toLong())
}.getOrNull()

// These commands only return an exit status. Discard output so a stalled su
// cannot block a pipe while we wait, and bound both authorization and execution.
private fun runStatus(command: String, seconds: Long): Int? = runCatching {
    val child = ProcessBuilder("su", "-c", command).redirectErrorStream(true)
        .redirectOutput(File("/dev/null")).start()
    try {
        child.outputStream.close()
        if (child.waitFor(seconds, TimeUnit.SECONDS)) child.exitValue() else null
    } finally {
        if (child.isAlive) child.destroyForcibly()
    }
}.getOrNull()

// Only called from the confirmation button, on Dispatchers.IO.
internal suspend fun restartSelected(context: Context, targets: Set<ScopeProcess>, sensitive: Boolean): String {
    if (targets.isEmpty() || targets.any { it.command(sensitive) == null }) return "选择已失效，请刷新"
    if (runStatus("""[ "$(id -u)" = 0 ]""", 20) != 0) return "未获得 Root 权限或请求超时，未执行重载"
    // Recheck after the permission prompt. Stop if the scope or any selected identity changed.
    val fresh = runningScopes(context) ?: return "框架查询失败，未执行重载"
    if (!fresh.containsAll(targets)) return "进程或作用域已变化，请重新选择"
    val sent = mutableSetOf<ScopeProcess>()
    val notes = mutableListOf<String>()
    for (item in targets) {
        currentCoroutineContext().ensureActive()
        val deadline = android.os.SystemClock.elapsedRealtime() / 1000 + 6
        val guard = """[ "$(cut -d. -f1 /proc/uptime)" -lt "$deadline" ] || exit 44; """
        when (runStatus(guard + (item.command(sensitive) ?: continue), 8)) {
            null, 44 -> { notes += "命令超时或不可用，已停止后续操作"; break }
            0 -> sent += item
            42 -> notes += "电话通话中或无法确认两卡空闲，已跳过"
            43 -> notes += "进程已变化，已跳过"
            else -> notes += "重载命令失败"
        }
    }
    if (sent.isEmpty()) return notes.distinct().joinToString("。").ifEmpty { "未执行重载" }
    delay(950)
    val after = runningScopes(context) ?: return "已请求重载，框架复查失败，请稍后刷新"
    var current = 0
    var stopped = 0
    for (item in sent) {
        val found = after.filter { it.uid == item.uid && it.process == item.process }
        when {
            found.isEmpty() -> stopped++
            found.all { it.code == BuildConfig.VERSION_CODE.toLong() && it.state == "UP_TO_DATE" } &&
                found.none { it.pid == item.pid } -> current++
        }
    }
    val pending = sent.size - current - stopped
    if (current > 0) notes += "已加载新版 $current 个"
    if (stopped > 0) notes += "框架暂未报告 $stopped 个进程，请重新打开应用后刷新"
    if (pending > 0) notes += "$pending 个未确认重载，请稍后刷新"
    return notes.distinct().joinToString("。")
}