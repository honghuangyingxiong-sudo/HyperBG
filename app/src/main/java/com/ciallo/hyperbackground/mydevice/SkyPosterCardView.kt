package com.ciallo.hyperbackground.mydevice

import android.content.Context
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.ciallo.hyperbackground.appearance.SettingsAppearanceSource

/** Poster mode. The source image is user-selected; wallpaper is the static fallback. */
internal class SkyPosterCardView(context: Context, stock: View, source: SettingsAppearanceSource) : LinearLayout(context) {
    private val banner = LinearLayout(context)
    private val picture = ImageView(context)
    private val headline = TextView(context)
    private val slogan = TextView(context)
    private val logo = TextView(context)
    private val version = TextView(context)
    private var imageKey: String? = null
    init {
        orientation = VERTICAL
        clipRounded(dp(20).toFloat())
        background = cosSolidCard(context, dp(20).toFloat())
        isClickable = true
        isFocusable = true
        setOnClickListener { stock.performClick() }
        banner.orientation = HORIZONTAL
        banner.gravity = Gravity.CENTER_VERTICAL
        banner.setPadding(dp(12), dp(8), dp(12), 0)
        addView(banner, LayoutParams(-1, 0, 1f))
        picture.scaleType = ImageView.ScaleType.FIT_CENTER
        picture.contentDescription = "机型海报"
        val imageViewport = FrameLayout(context).apply {
            clipChildren = true
            clipToPadding = true
        }
        banner.addView(imageViewport, LayoutParams(0, -1, 0.9f))
        imageViewport.addView(picture, FrameLayout.LayoutParams(-1, -1))
        picture.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            view.pivotX = view.width / 2f
            view.pivotY = 0f
        }
        val labels = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), 0, dp(8))
        }
        banner.addView(labels, LayoutParams(0, -1, 1.1f))
        headline.apply {
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textSize = 18f
            setTextColor(0xffffffff.toInt())
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        slogan.apply {
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(0xf0ffffff.toInt())
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        labels.addView(headline, LayoutParams(-1, -2))
        labels.addView(slogan, LayoutParams(-1, -2).apply { topMargin = dp(10) })
        val footer = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
        }
        logo.apply {
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            includeFontPadding = false
            val value = android.text.SpannableString("Xiaomi HyperOS")
            value.setSpan(android.text.style.ForegroundColorSpan(0xff5278db.toInt()), 12, 14, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text = value
        }
        version.apply {
            textSize = 13f
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 2
            includeFontPadding = false
        }
        footer.addView(logo, LayoutParams(-2, -2))
        footer.addView(version, LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        addView(footer, LayoutParams(-1, dp(40)))
        refresh(source)
    }

    fun refresh(source: SettingsAppearanceSource) {
        headline.textSize = source.skyTitleSize.coerceIn(12, 26).toFloat()
        slogan.textSize = source.skySloganSize.coerceIn(10, 22).toFloat()
        (slogan.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
            val gap = dp(source.skyTextGap.coerceIn(0, 24))
            if (params.topMargin != gap) {
                params.topMargin = gap
                slogan.layoutParams = params
            }
        }
        val zoom = source.skyImageScale.coerceIn(50, 200) / 100f
        picture.pivotX = picture.width / 2f
        picture.pivotY = 0f
        picture.scaleX = zoom
        picture.scaleY = zoom
        picture.translationX = dp(source.skyImageX.coerceIn(-60, 60)).toFloat()
        picture.translationY = dp(source.skyImageY.coerceIn(-60, 60)).toFloat()
        val accent = monetAccent(context)
        val night = isNight()
        background = cosSolidCard(context, dp(20).toFloat())
        banner.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xff666475.toInt(), 0xff99909e.toInt()))
        val primary = if (night) 0xfff5f5f7.toInt() else 0xff17171a.toInt()
        logo.setTextColor(primary)
        version.setTextColor(primary)
        headline.text = source.tutorialCardTitle.ifBlank {
            prop("ro.product.marketname").ifBlank { prop("ro.product.vendor.marketname").ifBlank { Build.MODEL } }
        }
        slogan.text = source.tutorialCardSlogan.ifBlank { "多一面 更精彩" }
        val os = prop("ro.mi.os.version.incremental").ifBlank { Build.VERSION.INCREMENTAL }
        val shortVersion = Regex("[0-9]+(?:\\.[0-9]+){2,3}").find(os)?.value ?: os
        version.text = "${source.tutorialCardAuthor.ifBlank { "OS版本" }} | $shortVersion"
        if (imageKey != source.cacheKey()) {
            imageKey = source.cacheKey()
            val image = runCatching {
                if (source.exists && !source.isVideo) ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.contentResolver, source.uri)) { decoder, info, _ ->
                    val max = maxOf(info.size.width, info.size.height)
                    if (max > 1000) decoder.setTargetSampleSize((max + 999) / 1000)
                } else null
            }.getOrNull()
            picture.setImageDrawable(image)
            if (image != null) { StaticHomeWallpaper.cancel(picture); picture.background = null; picture.scaleType = ImageView.ScaleType.FIT_CENTER }
        }
        if (picture.drawable == null || !source.exists) {
            picture.scaleType = ImageView.ScaleType.FIT_CENTER
            StaticHomeWallpaper.request(context, picture) { bitmap ->
                picture.setImageBitmap(bitmap)
                picture.setBackgroundColor(if (bitmap == null) accent else android.graphics.Color.TRANSPARENT)
            }
        }
    }
    private fun prop(key: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, key) as? String
    }.getOrNull().orEmpty()
}

/** Real used/free ratio, not fabricated app-category breakdown. */
internal class SkyStorageRing(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bounds = RectF()
    var accent: Int = 0xff5278db.toInt()
        set(value) { field = value; invalidate() }
    var ratio: Float = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        paint.strokeWidth = size * .22f
        val inset = paint.strokeWidth / 2f + 1f
        bounds.set((width-size)/2f+inset, (height-size)/2f+inset, (width+size)/2f-inset, (height+size)/2f-inset)
        paint.color = 0xffb8bcc4.toInt()
        canvas.drawArc(bounds, 0f, 360f, false, paint)
        paint.color = accent
        canvas.drawArc(bounds, -90f, ratio * 360f, false, paint)
    }
}
