package com.ciallo.hyperbackground.island

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ciallo.hyperbackground.BackgroundContract
import com.ciallo.hyperbackground.HyperBackgroundApp
import com.ciallo.hyperbackground.ui.MainActivity
import com.ciallo.hyperbackground.ui.components.SliderPreference
import com.ciallo.hyperbackground.ui.components.UiCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.SwitchPreference

@Composable
internal fun IslandSettingsCard(activity: MainActivity) {
    val prefs = activity.config
    var draft by remember { mutableStateOf(IslandConfig.read(prefs)) }
    var expanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun save() {
        if (busy) return
        val snapshot = draft
        busy = true
        scope.launch {
            try {
                val verified = withContext(Dispatchers.IO) {
                    check(snapshot.write(prefs.edit()).commit()) { "本地保存失败" }
                    check(IslandConfig.read(prefs) == snapshot) { "本地读回不一致" }
                    val service = HyperBackgroundApp.xposedService ?: return@withContext false
                    val remote = service.getRemotePreferences(BackgroundContract.PREFS)
                    val keys = listOf(WIDTH_ENABLED, BIG_WIDTH, SMALL_WIDTH, SPACING_ENABLED, SPACING)
                    if (!keys.all { remote.contains(it) } || IslandConfig.read(remote) != snapshot) {
                        check(snapshot.write(remote.edit()).commit()) { "LSPosed 远程保存失败" }
                    }
                    check(keys.all { remote.contains(it) } && IslandConfig.read(remote) == snapshot) { "LSPosed 远程读回不一致" }
                    true
                }
                message = if (verified) "核验成功：本地与 LSPosed 参数一致；重启手机后测试。"
                else "已保存本地配置，LSPosed 尚未同步；连接后再点保存。"
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { message = "保存失败：${e.message ?: e.javaClass.simpleName}" }
            finally { busy = false }
        }
    }
    UiCard(activity, Modifier.fillMaxWidth()) {
        Column {
            TextButton(text = if (expanded) "收起灵动岛设置" else "展开灵动岛设置", onClick = { expanded = !expanded })
            if (expanded) {
                Text("基于 HyperChanger 原生尺寸调节。需勾选系统界面（com.android.systemui）及系统界面插件（miui.systemui.plugin，如可选）作用域，关闭其他模块的同类调节。调整后点保存，重启手机生效。", modifier = Modifier.padding(16.dp))
                SwitchPreference(title = "自定义灵动岛宽度", checked = draft.widthEnabled, enabled = !busy, onCheckedChange = { draft = draft.copy(widthEnabled = it) })
                if (draft.widthEnabled) {
                    SliderPreference(label = "大岛最小宽度", value = draft.big.toFloat(), range = 108f..190f, suffix = " dp", defaultValue = 108f, continuous = true, onValueChange = { draft = draft.copy(big = it.roundToInt().coerceIn(BIG_RANGE)) }, onValueChangeFinished = { draft = draft.copy(big = it.roundToInt().coerceIn(BIG_RANGE)) })
                    SliderPreference(label = "小岛宽度", value = draft.small.toFloat(), range = 1f..100f, suffix = " dp", defaultValue = 34f, continuous = true, onValueChange = { draft = draft.copy(small = it.roundToInt().coerceIn(SMALL_RANGE)) }, onValueChangeFinished = { draft = draft.copy(small = it.roundToInt().coerceIn(SMALL_RANGE)) })
                }
                SwitchPreference(title = "自定义双岛间距", checked = draft.spacingEnabled, enabled = !busy, onCheckedChange = { draft = draft.copy(spacingEnabled = it) })
                if (draft.spacingEnabled) {
                    SliderPreference(label = "间距偏移", value = draft.spacing.toFloat(), range = -10f..50f, suffix = " dp", defaultValue = 0f, continuous = true, onValueChange = { draft = draft.copy(spacing = it.roundToInt().coerceIn(SPACING_RANGE)) }, onValueChangeFinished = { draft = draft.copy(spacing = it.roundToInt().coerceIn(SPACING_RANGE)) })
                }
                TextButton(text = "恢复默认（关闭自定义）", onClick = { if (!busy) { draft = IslandConfig(); message = "已恢复默认草稿，请点保存。" } })
                TextButton(text = if (busy) "保存中…" else "保存并同步", onClick = { save() })
                if (message.isNotBlank()) Text(message, modifier = Modifier.padding(16.dp))
            }
        }
    }
}
