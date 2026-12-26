package com.ciallo.hyperbackground.ui.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ciallo.hyperbackground.signal.*
import com.ciallo.hyperbackground.ui.MainActivity
import com.ciallo.hyperbackground.ui.components.UiCard
import com.ciallo.hyperbackground.ui.components.SliderPreference
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference

@Composable
internal fun SignalSettingsCard(activity: MainActivity, section: Int, revision: Int, onReset: () -> Unit) {
    val prefs = activity.config
    UiCard(activity, Modifier.fillMaxWidth()) {
        Column {
            key(revision) {
                when (section) {
                    0 -> {
                        Text("实验功能：仅作用于系统界面。请先关闭其他信号栏模块；修改后重启手机生效。异常时在 LSPosed 取消系统界面作用域并重启。", modifier = Modifier.padding(16.dp))
                        SignalSwitch(activity, KEY_SIGNAL_PORT_ENABLED, "启用信号栏美化（重启生效）")
                        SignalSwitch(activity, KEY_HIDE_MOBILE_DATA_ACTIVITY, "隐藏移动数据上下行箭头（重启生效）")
                        SignalSwitch(activity, KEY_HIDE_WIFI_DATA_ACTIVITY, "隐藏 Wi-Fi 上下行箭头（重启生效）")
                    }
                    1 -> {
                        SignalChoice(activity, KEY_MOBILE_NETWORK_TYPE_MODE, "网络制式文字", listOf("系统默认", "独立文字", "隐藏"))
                        SignalChoice(activity, KEY_MOBILE_NETWORK_TYPE_POSITION, "制式位置", listOf("信号左侧", "信号右侧"))
                        SignalChoice(activity, KEY_MOBILE_NETWORK_TYPE_DISPLAY_LOGIC, "独立文字显示逻辑", listOf("始终显示", "使用移动数据时"))
                    }
                    2 -> {
                        var text by remember { mutableStateOf(prefs.getString(KEY_MOBILE_NETWORK_TYPE_CUSTOM_TEXT, "").orEmpty()) }
                        TextField(value = text, onValueChange = { text = it.take(12); prefs.edit().putString(KEY_MOBILE_NETWORK_TYPE_CUSTOM_TEXT, text).apply() }, label = "自定义制式文字（留空跟随真实网络）", useLabelAsPlaceholder = true, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp))
                        SignalSwitch(activity, KEY_MOBILE_NETWORK_TYPE_BOLD, "制式文字加粗")
                    }
                    3 -> {
                        SignalSwitch(activity, KEY_MOBILE_NETWORK_TYPE_SHRINK_5GA_A, "缩小 5GA 的 A")
                        SignalSlider(activity, KEY_MOBILE_NETWORK_TYPE_SCALE, "制式文字大小", 1f, 0.5f..2f, " 倍")
                        SignalSlider(activity, KEY_MOBILE_NETWORK_TYPE_VERTICAL_OFFSET, "制式文字上下位置", 0f, -8f..8f, " dp")
                    }
                    4 -> {
                        SignalSlider(activity, KEY_MOBILE_NETWORK_TYPE_LEFT_MARGIN, "制式文字左间距", 0f, -8f..8f, " dp")
                        SignalSlider(activity, KEY_MOBILE_NETWORK_TYPE_RIGHT_MARGIN, "制式文字右间距", 0f, -8f..8f, " dp")
                    }
                    5 -> {
                        SignalChoice(activity, KEY_MOBILE_SIGNAL_HIDE_MODE, "原生信号隐藏（建议默认）", listOf("不隐藏", "隐藏非数据卡", "全部隐藏"))
                        TextButton(text = "恢复信号默认设置（重启生效）", onClick = {
                            val editor = prefs.edit()
                            SIGNAL_KEYS.forEach { editor.remove(it) }
                            editor.apply()
                            onReset()
                        })
                    }
                }
            }
        }
    }
}

@Composable private fun SignalSwitch(activity: MainActivity, pref: String, label: String) {
    var value by remember { mutableStateOf(activity.config.getBoolean(pref, false)) }
    SwitchPreference(title = label, checked = value, onCheckedChange = { value = it; activity.config.edit().putBoolean(pref, it).apply() })
}
@Composable private fun SignalChoice(activity: MainActivity, pref: String, label: String, choices: List<String>) {
    var value by remember { mutableIntStateOf(activity.config.getInt(pref, 0).coerceIn(choices.indices)) }
    OverlayDropdownPreference(title = label, items = choices, selectedIndex = value, onSelectedIndexChange = { value = it; activity.config.edit().putInt(pref, it).apply() })
}
@Composable private fun SignalSlider(activity: MainActivity, pref: String, label: String, default: Float, range: ClosedFloatingPointRange<Float>, suffix: String) {
    var value by remember { mutableFloatStateOf(activity.config.getFloat(pref, default).coerceIn(range)) }
    SliderPreference(label = label, value = value, range = range, suffix = suffix, defaultValue = default, decimal = true, continuous = true,
        onValueChange = { value = it }, onValueChangeFinished = { value = it; activity.config.edit().putFloat(pref, it).apply() })
}
private val SIGNAL_KEYS = listOf(KEY_SIGNAL_PORT_ENABLED, KEY_HIDE_MOBILE_DATA_ACTIVITY, KEY_HIDE_WIFI_DATA_ACTIVITY, KEY_MOBILE_NETWORK_TYPE_BOLD, KEY_MOBILE_NETWORK_TYPE_CUSTOM_TEXT, KEY_MOBILE_NETWORK_TYPE_DISPLAY_LOGIC, KEY_MOBILE_NETWORK_TYPE_LEFT_MARGIN, KEY_MOBILE_NETWORK_TYPE_MODE, KEY_MOBILE_NETWORK_TYPE_POSITION, KEY_MOBILE_NETWORK_TYPE_RIGHT_MARGIN, KEY_MOBILE_NETWORK_TYPE_SCALE, KEY_MOBILE_NETWORK_TYPE_SHRINK_5GA_A, KEY_MOBILE_NETWORK_TYPE_VERTICAL_OFFSET, KEY_MOBILE_SIGNAL_HIDE_MODE)
