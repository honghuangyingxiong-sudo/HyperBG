package com.ciallo.hyperbackground

import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import com.ciallo.hyperbackground.dynamic.material.DynamicFrostDrawable

internal class MmsEditorGlass(val row: ViewGroup) : Drawable(), View.OnLayoutChangeListener {
    private val density = row.resources.displayMetrics.density
    private val night = row.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val frost = DynamicFrostDrawable(row.context) {
        HookRuntime.log("[HyperBackground] MMS glass tint fallback: " + it.javaClass.simpleName)
    }
    private fun find(name: String): View? {
        val id = row.resources.getIdentifier(name, "id", "com.android.mms")
        return if (id == 0) null else row.findViewById<View>(id)
    }
    private val editor = find("bottom_editor")
    private val controls = listOfNotNull(editor, find("new_add"), find("switch_btn"), find("send_button"))
    private val input = find("embedded_text_editor") as? EditText
    private val text = input?.textColors
    private val hint = input?.hintTextColors
    private val previous = row.background
    private val box = Rect()
    private val rect = RectF()
    private val path = Path()
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density * 0.65f
        color = if (night) 0x50ffffff else 0x36000000
    }
    init {
        frost.configure(if (night) 0xcd11141a.toInt() else 0xe6ffffff.toInt(), 22, density)
        frost.bindHost(row)
        controls.forEach { it.addOnLayoutChangeListener(this) }
        input?.setTextColor(if (night) Color.WHITE else 0xff101318.toInt())
        input?.setHintTextColor(if (night) 0xffeceef2.toInt() else 0xff383d47.toInt())
        row.background = this
        HookRuntime.log("[HyperBackground] MMS glass controls=" + controls.size + " input=" + (input != null))
    }
    override fun onLayoutChange(v: View, l: Int,t: Int,r: Int,b: Int,ol: Int,ot: Int,or: Int,ob: Int) = invalidateSelf()
    override fun draw(canvas: Canvas) {
        frost.beginFrame()
        try {
            for (v in controls) {
                if (!v.isShown || v.width <= 0 || v.height <= 0) continue
                var parent = v.parent
                while (parent is View && parent !== row) parent = parent.parent
                if (parent !== row) continue
                box.set(0,0,v.width,v.height)
                row.offsetDescendantRectToMyCoords(v,box)
                rect.set(box)
                val radius = if (v === editor) minOf(16f*density, rect.height()/2f) else minOf(rect.width(),rect.height())/2f
                path.rewind()
                path.addRoundRect(rect,radius,radius,Path.Direction.CW)
                frost.drawGroup(canvas,rect,path)
                canvas.drawPath(path,rim)
            }
        } finally { frost.endFrame() }
    }
    fun release() {
        controls.forEach { it.removeOnLayoutChangeListener(this) }
        if (row.background === this) row.background = previous
        text?.let { input?.setTextColor(it) }
        hint?.let { input?.setHintTextColor(it) }
        frost.dispose()
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
