package com.ciallo.hyperbackground.diagnostics

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.ciallo.hyperbackground.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** 仅由问题诊断按钮在 IO 线程调用，不订阅日志或写入常驻记录。 */
internal object DiagnosticExport {
    data class Result(val uri: Uri, val fileName: String, val count: Int, val status: String)
    private data class Capture(val status: String, val rows: List<String> = emptyList())

    // 固定只读命令。先限定文件、字节和模块，再把候选行交给结构化解析器。
    private val frameworkScript = """
        echo HB_ROOT
        cd /data/adb/lspd/log || exit 2
        for kind in modules verbose; do
            last=
            for file in "${'$'}kind"_*.log; do
                [ -f "${'$'}file" ] && [ ! -L "${'$'}file" ] && [ -r "${'$'}file" ] && last="${'$'}file"
            done
            [ -n "${'$'}last" ] || continue
            echo HB_FILE
            tail -c 1048576 "${'$'}last" | grep -F '[com.ciallo.hyperbackground,' | cut -c 1-1025 | tail -n 320
        done
        exit 0
    """.trimIndent()

    private fun capture(framework: Boolean): Capture {
        val command = if (framework) listOf("su", "-c", frameworkScript) else
            listOf("/system/bin/logcat", "-d", "-t", "250", "-v", "time", "-s") +
                DiagnosticLog.tags.map { if (it == "AndroidRuntime") "$it:E" else "$it:V" }
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).start()
        } catch (_: IOException) {
            return Capture(if (framework) "denied" else "error")
        } catch (_: SecurityException) {
            return Capture("denied")
        }

        // 读取管道和等待退出并行，避免缓冲区写满或 Root 授权未响应导致导出卡住。
        val reader = FutureTask {
            process.inputStream.use { input ->
                val bytes = ByteArrayOutputStream()
                val block = ByteArray(8192)
                while (true) {
                    val n = input.read(block)
                    if (n < 0) break
                    val remaining = 768 * 1024 - bytes.size()
                    if (remaining > 0) bytes.write(block, 0, minOf(n, remaining))
                }
                bytes.toString("UTF-8")
            }
        }
        return try {
            process.outputStream.close()
            Thread(reader, "HyperBG-export").apply { isDaemon = true }.start()
            if (!process.waitFor(if (framework) 8L else 3L, TimeUnit.SECONDS)) return Capture("timeout")
            val raw = reader.get(1, TimeUnit.SECONDS)
            if (framework && raw.lineSequence().none { it == "HB_ROOT" }) return Capture("denied")
            if (process.exitValue() != 0) return Capture("error")
            if (framework && raw.lineSequence().none { it == "HB_FILE" }) return Capture("empty")
            val rows = DiagnosticLog.events(raw.lineSequence(), framework)
            Capture(if (rows.isEmpty()) "empty" else "ok", rows)
        } catch (_: TimeoutException) {
            Capture("timeout")
        } catch (_: Exception) {
            Capture("error")
        } finally {
            if (process.isAlive) process.destroyForcibly()
            reader.cancel(true)
        }
    }

    fun save(context: Context, includeFramework: Boolean): Result {
        val now = Date()
        val snapshot = runCatching { DiagnosticSnapshot.collect(context) }
            .getOrElse { "HyperBG v" + BuildConfig.VERSION_CODE + " 读取环境信息失败，请检查模块与框架的连接。" }
        val app = capture(false)
        val hooks = if (includeFramework) capture(true) else Capture("basic")
        val summary = buildString {
            appendLine(SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(now))
            appendLine(snapshot)
            appendLine("【近期事件】仅保留识别到的 HyperBG 记录，空表不能证明 Hook 未运行。")
            appendLine("hooks.tsv  LSPosed  " + hooks.status + "  " + hooks.rows.size + " 条")
            appendLine("logcat.tsv  模块自身  " + app.status + "  " + app.rows.size + " 条")
            appendLine("basic 未请求框架日志，ok 已收录，empty 无匹配，denied 未授权，timeout 超时，error 读取失败。")
            appendLine("INJECTED 记录模块注入，HOOK_INSTALLED 记录已安装的 Hook，均不代表界面效果。")
            appendLine("APPLIED 表示全局背景已挂载，尚未确认首帧显示。MISSING_SOURCE 表示全局背景缺少可用配置。")
            appendLine("SKIP 仅跳过全局通道。HOME_CHANNEL 和 DEVICE_PAGE 表示主页与我的设备由独立通道处理。")
            appendLine("GLASS_OFF 设置玻璃关闭，WALLPAPER_OFF 全局壁纸关闭，APP_DISABLED 整包禁用，COMPONENT_OFF 组件禁用。")
            appendLine("TRANSIENT 临时窗口，PAGE_FILTER 页面过滤，DEDICATED_CHANNEL 专用通道。")
            if (hooks.rows.isNotEmpty()) {
                appendLine("\n【日志中的历史注入】v= 取自同进程、同 PID 此前的注入记录。当前状态请看上方框架快照。")
                val history = DiagnosticLog.injectionHistory(hooks.rows)
                if (history.isEmpty()) appendLine("本次记录中没有可确认的注入版本。")
                else history.forEach { appendLine(it) }
            }
        }
        val name = "HyperBG-v" + BuildConfig.VERSION_CODE + "-" +
            SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(now) + ".zip"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/HyperBG")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Cannot create diagnostic archive")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("Cannot open diagnostic archive")
            DiagnosticLog.writeZip(out, summary, hooks.rows, app.rows)
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            if (resolver.update(uri, values, null, null) != 1) throw IOException("Cannot publish archive")
        } catch (failure: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw failure
        }
        val status = if (hooks.status == "basic" && app.status in listOf("error", "timeout")) app.status else hooks.status
        return Result(uri, name, app.rows.size + hooks.rows.size, status)
    }
}
