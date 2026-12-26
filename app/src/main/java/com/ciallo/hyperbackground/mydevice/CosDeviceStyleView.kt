package com.ciallo.hyperbackground.mydevice

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings as AndroidSettings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import com.ciallo.hyperbackground.appearance.COS_CARD_DEFAULT_SIGNATURE
import com.ciallo.hyperbackground.appearance.COS_CARD_DEFAULT_SUBTITLE
import com.ciallo.hyperbackground.appearance.COS_CARD_DEFAULT_TITLE
import com.ciallo.hyperbackground.appearance.DEVICE_INTERFACE_STYLE_FOUR
import com.ciallo.hyperbackground.appearance.SettingsAppearanceSource
import java.util.Locale
import kotlin.math.roundToInt

/**
 * COS OS4「我的设备」样式（移植自设置美化源码 CustomAppearanceRenderer）。
 *
 * 顶部大卡：半透明玻璃底 + 左侧标题/副标题/签名 + 右侧壁纸手机缩略图与实时时钟。
 * 与本模块样式1/样式3一致，挂进系统全屏 overlay 宿主 miui_version_card_view，
 * 由宿主 session 逐帧同步 version_layout 的位移/缩放/透明度，保留吸顶滚走动画。
 */
class CosTopCardView(
    context: Context,
    private val stock: View,
    source: SettingsAppearanceSource,
) : FrameLayout(context) {
    private val posterCard = if (source.deviceInterfaceStyle == DEVICE_INTERFACE_STYLE_FOUR) SkyPosterCardView(context, stock, source) else null
    private val wash = View(context)
    private val titleView = buildText(32, false)
    private val subtitleView = buildText(16, false)
    private val signatureView = buildText(13, false)
    private val wallpaper = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }

    init {
        clipToPadding = false
        // overlay 挂载时 layoutParams 已提供左右 12dp 边距与顶部状态栏间距，
        // 根布局只保留卡片上下留白（玻璃卡 150dp，含上下边共 180dp 占位）。
        setPadding(0, dp(16), 0, dp(14))

        if (posterCard != null) {
            addView(posterCard, LayoutParams(LayoutParams.MATCH_PARENT, dp(150)))
        } else {
        val card = FrameLayout(context).apply { clipRounded(dp(20).toFloat()) }
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, dp(150)))
        card.addView(wash, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(16), 0)
        }
        card.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val labels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        content.addView(labels, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        titleView.maxLines = 1
        titleView.setAutoSizeTextTypeUniformWithConfiguration(20, 32, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        subtitleView.maxLines = 2
        signatureView.maxLines = 2
        labels.addView(titleView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        labels.addView(subtitleView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        labels.addView(signatureView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        val phoneHost = FrameLayout(context).apply {
            clipChildren = true
            clipToPadding = true
        }
        content.addView(phoneHost, LinearLayout.LayoutParams(dp(100), dp(150)).apply {
            marginStart = dp(10)
            marginEnd = dp(3)
        })

        val phone = FrameLayout(context).apply { clipRounded(dp(14).toFloat()) }
        phoneHost.addView(phone, LayoutParams(LayoutParams.MATCH_PARENT, dp(150)).apply {
            topMargin = dp(18)
        })

        wallpaper.setBackgroundColor(monetAccent(context))
        phone.addView(wallpaper, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        phone.addView(View(context).apply { setBackgroundColor(0x22000000) },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        phone.addView(buildClock(18f, "hh:mm:ss", "HH:mm:ss"), frameWrap(Gravity.TOP or Gravity.START, 7, 10))
        phone.addView(buildClock(12.6f, "dd/MM", "dd/MM"), frameWrap(Gravity.TOP or Gravity.START, 7, 30))
        phone.addView(buildClock(12.6f, "EEE", "EEE"), frameWrap(Gravity.TOP or Gravity.START, 7, 44))

        val border = GradientDrawable().apply {
            setColor(android.graphics.Color.TRANSPARENT)
            cornerRadius = dp(14).toFloat()
            setStroke(dp(3), 0xccffffff.toInt())
        }
        phone.foreground = border
        }

        isClickable = true
        isFocusable = true
        setOnClickListener { stock.performClick() }
        isLongClickable = false

        refresh(source)
    }

    fun refresh(source: SettingsAppearanceSource) {
        if (posterCard != null) { posterCard.refresh(source); return }
        val night = isNight()
        val accent = monetAccent(context)
        StaticHomeWallpaper.request(context, wallpaper) { bitmap -> wallpaper.setImageBitmap(bitmap) }
        val rawTitle = source.cosCardTitle.ifBlank { COS_CARD_DEFAULT_TITLE }
        val spanned = SpannableString(rawTitle)
        val accentStart = rawTitle.lastIndexOf("OS")
        if (accentStart >= 0) {
            spanned.setSpan(
                ForegroundColorSpan(accent),
                accentStart,
                rawTitle.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        titleView.text = spanned
        titleView.setTextColor(accent)
        subtitleView.text = if (source.cosCardSubtitle == COS_CARD_DEFAULT_SUBTITLE) Build.MODEL else source.cosCardSubtitle
        subtitleView.setTextColor(if (night) 0xd9f5f5f7.toInt() else 0xcc17171a.toInt())
        signatureView.text = if (source.cosCardSignature == COS_CARD_DEFAULT_SIGNATURE) {
            val version = runCatching {
                val type = Class.forName("android.os.SystemProperties")
                type.getMethod("get", String::class.java).invoke(null, "ro.mi.os.version.incremental") as? String
            }.getOrNull().orEmpty().ifBlank { Build.VERSION.INCREMENTAL }
            "OS 版本：$version"
        } else source.cosCardSignature
        signatureView.setTextColor(if (night) 0x99f5f5f7.toInt() else 0x9917171a.toInt())
        // 卡面材质：柔光玻璃 → 磨砂 → 纯色 → 透明（不支持时直接透明）。
        wash.background = cosSolidCard(context, dp(20).toFloat())
    }

    private fun buildText(sp: Int, bold: Boolean) = TextView(context).apply {
        textSize = sp.toFloat()
        gravity = Gravity.START
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        setLineSpacing(0f, 1.05f)
        includeFontPadding = false
    }

    private fun buildClock(sp: Float, format12: String, format24: String) = TextClock(context).apply {
        textSize = sp
        setTextColor(0xe6ffffff.toInt())
        format12Hour = format12
        format24Hour = format24
        includeFontPadding = false
    }

    private fun frameWrap(gravity: Int, startDp: Int, topDp: Int) =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, gravity).apply {
            marginStart = dp(startDp)
            topMargin = dp(topDp)
        }


}

/**
 * 设备名称 / 存储空间两张玻璃快卡。挂载方式与 [DeviceInfoCardsView] 一致：
 * 替换滚动流中原双卡容器，stock 卡片仅作为数据与点击来源。
 *
 * 性能约定（对应用户对逐帧卡顿的零容忍）：背景、字号、颜色等静态样式只在构造时
 * 设置一次；[attach] 后的每帧回调只更新文案与存储进度条，不分配 Drawable/Paint。
 */
class CosQuickCardsView(
    context: Context,
    private val nameSource: View,
    private val storageSource: View,
    private val poster: Boolean = false,
) : LinearLayout(context) {
    private val nameTitle = TextView(context)
    private val nameValue = TextView(context)
    private val storageTitle = TextView(context)
    private val storageValue = TextView(context)
    private val glyph = PhoneGlyphView(context)
    private val storageBar = StorageBarView(context)
    private val storageRing = SkyStorageRing(context)
    private val deviceCard: FrameLayout
    private val storageCard: FrameLayout
    private var attached = false
    private var lastUpdate = 0L

    private val updateListener = android.view.ViewTreeObserver.OnPreDrawListener {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastUpdate >= 500L) { lastUpdate = now; updateData() }
        true
    }

    init {
        orientation = HORIZONTAL
        clipChildren = false
        clipToPadding = false

        deviceCard = buildDeviceCard()
        addView(deviceCard, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = 0
            rightMargin = dp(if (poster) 6 else 8)
            bottomMargin = dp(8)
        })
        storageCard = buildStorageCard()
        addView(storageCard, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(if (poster) 6 else 4)
            rightMargin = 0
            bottomMargin = dp(8)
        })

        applyStaticStyle()
        updateData()
    }

    fun attach() {
        if (attached) return
        viewTreeObserver.addOnPreDrawListener(updateListener)
        attached = true
        lastUpdate = 0L
        updateData()
    }

    fun dispose() {
        if (!attached) return
        runCatching { viewTreeObserver.removeOnPreDrawListener(updateListener) }
        attached = false
    }

    private fun buildDeviceCard(): FrameLayout = FrameLayout(context).apply {
        clipRounded(dp(19).toFloat())
        isClickable = true
        isFocusable = true
        setOnClickListener { nameSource.performClick() }
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14), 0, dp(14), dp(12))
        }
        minimumHeight = dp(130)
        addView(content, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        if (poster) {
            content.addView(nameTitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            content.addView(nameValue, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            content.addView(glyph, LinearLayout.LayoutParams(dp(48), dp(48)).apply { topMargin = dp(14) })
        } else {
        val iconSlot = FrameLayout(context)
        content.addView(iconSlot, LinearLayout.LayoutParams(dp(38), dp(38)).apply {
            topMargin = dp(16)
        })
        iconSlot.addView(glyph, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.START or Gravity.CENTER_VERTICAL))
        content.addView(nameTitle, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        content.addView(nameValue, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
        }
    }

    private fun buildStorageCard(): FrameLayout = FrameLayout(context).apply {
        clipRounded(dp(19).toFloat())
        isClickable = true
        isFocusable = true
        setOnClickListener { storageSource.performClick() }
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14), 0, dp(14), dp(12))
        }
        minimumHeight = dp(130)
        addView(content, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        if (poster) {
            content.addView(storageTitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            content.addView(storageValue, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            content.addView(storageRing, LinearLayout.LayoutParams(dp(48), dp(48)).apply { topMargin = dp(14) })
        } else {
        content.addView(storageBar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(38)).apply {
            topMargin = dp(16)
            leftMargin = dp(5)
            rightMargin = dp(5)
        })
        content.addView(storageTitle, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        content.addView(storageValue, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
        }
    }

    /** 背景、颜色、字号：构造时一次性设置。 */
    private fun applyStaticStyle() {
        val night = isNight()
        // 两张快卡的卡面同样交给卡片样式材质（不支持时透明）。
        deviceCard.background = cosSolidCard(context, dp(19).toFloat())
        storageCard.background = cosSolidCard(context, dp(19).toFloat())
        val primary = if (night) 0xfff5f5f7.toInt() else 0xff111114.toInt()
        val secondary = if (night) 0xffaaaab2.toInt() else 0xff777780.toInt()
        listOf(nameTitle, storageTitle).forEach {
            it.setTextColor(primary)
            it.textSize = 16f
            it.includeFontPadding = false
        }
        listOf(nameValue, storageValue).forEach {
            it.setTextColor(secondary)
            it.textSize = 14f
            it.includeFontPadding = false
            it.maxLines = 4
            it.ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val accent = monetAccent(context)
        glyph.setAccent(if (poster) 0xff43b9dd.toInt() else accent)
        storageBar.setAccent(accent)
        storageRing.accent = accent
    }

    /** 每帧只更新文本与进度，零对象分配。 */
    private fun updateData() {
        val name = childText(nameSource, "title").ifBlank { "设备名称" }
        if (nameTitle.text.toString() != name) nameTitle.text = name
        val value = resolveDeviceName()
        if (nameValue.text.toString() != value) nameValue.text = value
        val title = childText(storageSource, "title").ifBlank { "存储空间" }
        if (storageTitle.text.toString() != title) storageTitle.text = title
        val stockStorage = childText(storageSource, "summary")
        val storage = if (stockStorage.contains("GB", true) || stockStorage.contains("TB", true)) stockStorage else computeStorageText()
        if (storageValue.text.toString() != storage) storageValue.text = storage
        val ratio = if (STORAGE_VALUE.findAll(stockStorage).take(2).count() == 2) storageFraction(stockStorage) / 1000f else computeStorageRatio()
        if (storageBar.ratio != ratio) storageBar.ratio = ratio
        if (storageRing.ratio != ratio) storageRing.ratio = ratio
    }

    private fun resolveDeviceName(): String {
        childText(nameSource, "summary").takeIf { it.isNotBlank() }?.let { return it }
        runCatching {
            AndroidSettings.Global.getString(context.contentResolver, AndroidSettings.Global.DEVICE_NAME)
                ?.takeIf { it.isNotBlank() }?.let { return it.trim() }
        }
        return Build.MODEL ?: "Android"
    }

    private fun computeStorageText(): String = runCatching {
        val stat = StatFs(Environment.getDataDirectory().absolutePath)
        val total = stat.totalBytes
        val used = total - stat.availableBytes
        val divisor = 1024.0 * 1024.0 * 1024.0
        val totalGb = total / divisor
        val usedGb = used / divisor
        val totalText = if (totalGb >= 100) totalGb.roundToInt().toString()
        else String.format(Locale.US, "%.1f", totalGb)
        String.format(Locale.US, "%.1fGB/%sGB", usedGb, totalText)
    }.getOrDefault("读取中")

    private fun computeStorageRatio(): Float = runCatching {
        val stat = StatFs(Environment.getDataDirectory().absolutePath)
        val total = stat.totalBytes
        if (total <= 0) 0f else (total - stat.availableBytes).toFloat() / total.toFloat()
    }.getOrDefault(0f).coerceIn(0f, 1f)
}

/** 强调色圆底 + 白色手机 glyph，对应源码 PhoneGlyph。 */
private class PhoneGlyphView(context: Context) : View(context) {
    private val circle = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val phone = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val cut = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

    init {
        circle.color = monetAccent(context)
        phone.color = android.graphics.Color.WHITE
        cut.color = circle.color
    }

    fun setAccent(color: Int) {
        circle.color = color
        cut.color = color
        invalidate()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawCircle(cx, cy, minOf(cx, cy), circle)
        val scale = minOf(width, height) / 32f
        canvas.drawRoundRect(9.2f * scale, 7.2f * scale, 22.6064f * scale, 24.8f * scale,
            1.4f * scale, 1.4f * scale, phone)
        canvas.drawRoundRect(13.5f * scale, 20.2f * scale, 18.5f * scale, 21.8f * scale,
            0.3f * scale, 0.3f * scale, cut)
    }
}

/** 存储横条，track 为强调色压暗，fill 为强调色，对应源码 StorageBar。 */
private class StorageBarView(context: Context) : View(context) {
    private val track = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    var ratio: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    init {
        setAccent(monetAccent(context))
    }

    fun setAccent(accent: Int) {
        fill.color = accent
        track.color = (accent and 0x00ffffff) or 0x33000000
        invalidate()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        val barHeight = resources.displayMetrics.density * 5f
        val top = (height - barHeight) / 2f
        val radius = barHeight / 2f
        canvas.drawRoundRect(0f, top, width.toFloat(), top + barHeight, radius, radius, track)
        if (ratio > 0f) {
            val right = minOf(width.toFloat(), maxOf(barHeight, width * ratio))
            canvas.drawRoundRect(0f, top, right, top + barHeight, radius, radius, fill)
        }
    }

    private fun darken(color: Int, factor: Float): Int = android.graphics.Color.rgb(
        (android.graphics.Color.red(color) * factor).roundToInt(),
        (android.graphics.Color.green(color) * factor).roundToInt(),
        (android.graphics.Color.blue(color) * factor).roundToInt(),
    )
}
