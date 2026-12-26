package com.ciallo.hyperbackground.ui.pages

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ciallo.hyperbackground.BuildConfig
import com.ciallo.hyperbackground.diagnostics.DiagnosticLog
import com.ciallo.hyperbackground.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

@Composable
internal fun RestartScopesDialog(activity: MainActivity, show: Boolean, onDismissRequest: () -> Unit) {
    if (!show) return
    val app = activity.applicationContext
    val installed = BuildConfig.VERSION_CODE.toLong()
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var rows by remember { mutableStateOf<List<ScopeProcess>?>(null) }
    var chosen by remember { mutableStateOf(emptySet<ScopeProcess>()) }
    var sensitive by remember { mutableStateOf(false) }
    var allVersions by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }

    LaunchedEffect(revision) {
        loading = true
        chosen = emptySet()
        sensitive = false
        val result = withContext(Dispatchers.IO) { runningScopes(app) }
        rows = result
        allVersions = result.orEmpty().none { it.outdated(installed) }
        loading = false
    }
    val old = rows.orEmpty().filter { it.outdated(installed) }
    val visible = when {
        confirm -> chosen.toList()
        allVersions -> rows.orEmpty()
        else -> old
    }
    val hint = when {
        busy -> "正在复查进程和作用域，请稍候…"
        confirm -> "将结束所选进程。未保存的内容可能丢失，重新打开应用时加载 v$installed。"
        loading -> "正在读取 LSPosed…"
        rows == null -> "无法读取运行进程，请检查 LSPosed 连接和 API 102 支持。"
        rows.isNullOrEmpty() -> "框架未报告可操作的运行进程。"
        else -> "已安装 v$installed · 旧版 ${old.size} 个 · 已选 ${chosen.size} 个"
    }
    WindowDialog(
        title = if (confirm) "确认重载 ${chosen.size} 个进程" else "重启作用域",
        summary = hint,
        show = true,
        onDismissRequest = { if (!busy) { if (confirm) confirm = false else onDismissRequest() } },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (notice.isNotEmpty() && !confirm) Text(notice, fontSize = 14.sp)
            if (!loading && !confirm && !rows.isNullOrEmpty()) {
                if (old.isNotEmpty() && old.size != rows.orEmpty().size) {
                    CheckLine("同时显示当前版本", allVersions) {
                        allVersions = it
                        if (!it) chosen = chosen.filterTo(mutableSetOf()) { row -> row.outdated(installed) }
                    }
                }
                if (visible.any { it.sensitive }) {
                    CheckLine("允许选择敏感进程", sensitive) {
                        sensitive = it
                        if (!it) chosen = chosen.filterNotTo(mutableSetOf()) { row -> row.sensitive }
                    }
                }
            }
            if (confirm && chosen.any { it.sensitive }) {
                Text(if (chosen.any { it.owner == "com.android.phone" })
                    "移动网络会短暂断开。无法确认两卡空闲时将跳过电话进程。"
                else "敏感进程重载可能中断系统功能，请确认没有正在进行的任务。",
                    color = MiuixTheme.colorScheme.primary, fontSize = 14.sp)
            }
            if (!loading) key(confirm, allVersions) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.39f).dp)) {
                    items(visible, key = { it.pid }) { item ->
                        val locked = item.sensitive && !sensitive
                        val tag = when {
                            item.outdated(installed) -> "旧版"
                            item.state == "FAILED" -> "加载失败"
                            else -> "当前"
                        }
                        val title = "${DiagnosticLog.targets[item.owner]} · v${item.code} $tag" +
                            if (item.sensitive) " · 敏感" else ""
                        CheckLine(title, item in chosen, "${item.process}  #${item.pid}", !locked && !confirm && !busy) {
                            chosen = if (it) chosen + item else chosen - item
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(
                    modifier = Modifier.weight(1f), enabled = !busy, text = if (confirm) "返回" else "关闭",
                    onClick = { if (confirm) confirm = false else onDismissRequest() },
                )
                TextButton(
                    modifier = Modifier.weight(1f), enabled = !loading && !busy,
                    text = when {
                        busy -> "重载中"
                        confirm -> "确认重载"
                        chosen.isEmpty() -> "刷新列表"
                        else -> "下一步 (${chosen.size})"
                    },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        if (busy || loading) return@TextButton
                        when {
                            chosen.isEmpty() -> { notice = ""; revision++ }
                            !confirm -> confirm = true
                            else -> {
                                busy = true
                                val targets = chosen
                                val allowed = sensitive
                                scope.launch {
                                    try {
                                        notice = withContext(Dispatchers.IO) { restartSelected(app, targets, allowed) }
                                    } finally {
                                        busy = false
                                        confirm = false
                                        loading = true
                                        revision++
                                    }
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun CheckLine(
    title: String, checked: Boolean, detail: String? = null, enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .heightIn(min = 44.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, fontSize = 15.sp, color = if (enabled || checked) MiuixTheme.colorScheme.onSurface
                else MiuixTheme.colorScheme.onSurfaceVariantSummary)
            if (detail != null) Text(detail, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        Checkbox(ToggleableState(checked), null, enabled = enabled || checked)
    }
}
