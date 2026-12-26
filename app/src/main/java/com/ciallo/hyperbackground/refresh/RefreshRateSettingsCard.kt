package com.ciallo.hyperbackground.refresh

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ciallo.hyperbackground.BackgroundContract
import com.ciallo.hyperbackground.HyperBackgroundApp
import com.ciallo.hyperbackground.ui.MainActivity
import com.ciallo.hyperbackground.ui.components.UiCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.SwitchPreference

@Composable
internal fun RefreshRateSettingsCard(activity: MainActivity) {
    val prefs = activity.config
    var enabled by remember(activity) { mutableStateOf(prefs.getBoolean(MORE_FPS_KEY, false)) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    UiCard(activity, Modifier.fillMaxWidth()) {
        Column {
            SwitchPreference(
                title = "显示更多帧率设置项",
                checked = enabled,
                enabled = !busy,
                onCheckedChange = { enabled = it; message = "请点击保存并同步。" },
            )
            Text("基于 HyperChanger 原版。仅扩展刷新率选择列表，不超频、不强制高刷。需要勾选小米设置（com.xiaomi.misettings）作用域。关闭后重启小米设置可恢复原列表。", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            TextButton(text = if (busy) "保存中…" else "保存并同步", onClick = {
                if (!busy) {
                    val desired = enabled
                    busy = true
                    scope.launch {
                        try {
                            val verified = withContext(Dispatchers.IO) {
                                check(prefs.edit().putBoolean(MORE_FPS_KEY, desired).commit()) { "本地保存失败" }
                                check(prefs.contains(MORE_FPS_KEY) && prefs.getBoolean(MORE_FPS_KEY, !desired) == desired) { "本地读回不一致" }
                                val service = HyperBackgroundApp.xposedService ?: return@withContext false
                                val remote = service.getRemotePreferences(BackgroundContract.PREFS)
                                if (!remote.contains(MORE_FPS_KEY) || remote.getBoolean(MORE_FPS_KEY, !desired) != desired) {
                                    check(remote.edit().putBoolean(MORE_FPS_KEY, desired).commit()) { "LSPosed 保存失败" }
                                }
                                check(remote.contains(MORE_FPS_KEY) && remote.getBoolean(MORE_FPS_KEY, !desired) == desired) { "LSPosed 读回不一致" }
                                true
                            }
                            message = if (verified) "同步核验成功，请重启小米设置后测试。" else "已保存本地；LSPosed 未连接，请连接后再保存。"
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) { message = "保存失败：${e.message ?: e.javaClass.simpleName}" }
                        finally { busy = false }
                    }
                }
            })
            if (message.isNotBlank()) Text(message, modifier = Modifier.padding(16.dp))
        }
    }
}
