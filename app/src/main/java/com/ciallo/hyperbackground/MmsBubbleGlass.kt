package com.ciallo.hyperbackground

import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import com.ciallo.hyperbackground.dynamic.material.DynamicFrostDrawable
import java.util.IdentityHashMap

// Only bind message surfaces under the conversation's own list.
internal class MmsBubbleGlass(val list: ViewGroup) : ViewTreeObserver.OnGlobalLayoutListener,
    ViewTreeObserver.OnScrollChangedListener {
    private fun id(name: String) = list.resources.getIdentifier(name,"id","com.android.mms")
    private val item = id("message_item")
    private val body = id("message_body")
    private val card = id("with_banner_message_item")
    private val incoming = id("message_item_bubble_in_understand_container")
    private val buttons = listOf("text_left","text_center","text_right").map(::id).filter { it > 0 }
    private val active = IdentityHashMap<View, Bubble>()
    private var first: View? = null
    private var last: View? = null
    private var logged = false
    private var generation = 0
    init {
        list.viewTreeObserver.addOnGlobalLayoutListener(this)
        list.viewTreeObserver.addOnScrollChangedListener(this)
        onGlobalLayout()
    }
    override fun onScrollChanged() {
        if (first !== list.getChildAt(0) || last !== list.getChildAt(list.childCount-1)) onGlobalLayout()
    }
    override fun onGlobalLayout() {
        generation++
        first = list.getChildAt(0)
        last = list.getChildAt(list.childCount-1)
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i)
            val target = row.findViewById<View>(item) ?: continue
            val message = target.findViewById<View>(body) ?: continue
            if (message.visibility == View.GONE) continue
            val parentCard = row.findViewById<View>(card)
            val view = if (target.background != null) target else parentCard ?: continue
            val bg = view.background ?: continue
            val old = active[view]
            if (old != null && old === bg) {
                old.seen = generation
                continue
            }
            old?.release()
            if (bg is Bubble) continue
            val received = parentCard != null || target.findViewById<View>(incoming) != null ||
                target.javaClass.name.contains("ConstraintLayout")
            val glass = Bubble(view,bg,received,message as? TextView)
            glass.seen = generation
            active[view] = glass
            if (!logged) {
                logged = true
                HookRuntime.log("[HyperBackground] MMS84 bubble received=$received bg=" +
                    bg.javaClass.simpleName + " padding=" + view.paddingLeft + "/" + view.paddingRight +
                    " text=" + message.javaClass.simpleName)
            }
        }
        val it = active.values.iterator()
        while (it.hasNext()) {
            val g = it.next()
            if (g.seen != generation) { it.remove(); g.release() }
        }
    }
    fun release() {
        val tree = list.viewTreeObserver
        if (tree.isAlive) {
            tree.removeOnGlobalLayoutListener(this)
            tree.removeOnScrollChangedListener(this)
        }
        active.values.forEach { it.release() }
        active.clear()
    }

    private inner class Bubble(val host: View, val original: Drawable, received: Boolean,
        val text: TextView?) : DrawableWrapper(original) {
        var seen = 0
        val night = host.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val density = host.resources.displayMetrics.density
        val frost = DynamicFrostDrawable(host.context) {
            HookRuntime.log("[HyperBackground] MMS84 tint fallback: " + it.javaClass.simpleName)
        }
        val path = Path()
        val rect = RectF()
        val shape = Outline()
        val area = Rect()
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density * 0.8f
            color = if (night || !received) 0x60ffffff else 0xb0ffffff.toInt()
        }
        val links = text?.linkTextColors
        val labels = buttons.mapNotNull { host.findViewById<TextView>(it) }.map { it to it.textColors }
        init {
            frost.configure(when {
                !received -> 0xdb005441.toInt()
                night -> 0xbf0c121d.toInt()
                else -> 0xbaffffff.toInt()
            },32,density)
            frost.bindHost(host)
            val l=host.paddingLeft
            val t=host.paddingTop
            val r=host.paddingRight
            val b=host.paddingBottom
            host.background=this
            original.callback=this
            if (host.paddingLeft!=l || host.paddingTop!=t || host.paddingRight!=r || host.paddingBottom!=b)
                host.setPadding(l,t,r,b)
            text?.setLinkTextColor(if (!received || night) 0xffbde8ff.toInt() else 0xff003c7a.toInt())
            for ((label,_) in labels) label.setTextColor(if (night) 0xff96ffd1.toInt() else 0xff005235.toInt())
        }
        override fun draw(canvas: Canvas) {
            if (host.isPressed || host.isSelected || host.isActivated || bounds.isEmpty) {
                original.draw(canvas)
                return
            }
            original.getOutline(shape)
            if (!shape.getRect(area) || area.isEmpty) area.set(bounds)
            rect.set(area)
            val radius = if (shape.radius > 0) shape.radius else density*16f
            path.rewind()
            path.addRoundRect(rect,radius,radius,Path.Direction.CW)
            frost.beginFrame()
            try { frost.drawGroup(canvas,rect,path) } finally { frost.endFrame() }
            canvas.drawPath(path,line)
        }
        override fun getConstantState(): Drawable.ConstantState? = null
        fun release() {
            frost.dispose()
            if (host.background === this) host.background = original
            if (original.callback === this) original.callback = null
            links?.let { text?.setLinkTextColor(it) }
            for ((label,colors) in labels) label.setTextColor(colors)
        }
    }
}
