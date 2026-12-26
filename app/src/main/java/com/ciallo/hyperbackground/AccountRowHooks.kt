package com.ciallo.hyperbackground

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.os.Trace
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Modifier

/**
 * Only the presentation setters of MiuiSettings' account controller. The host still
 * runs updateStatus, its safety checks, account changes and the initial adapter bind.
 */
internal object AccountRowHooks {
    fun install(module: XposedModule, owner: Class<*>, loader: ClassLoader, binding: HomeBind) {
        runCatching {
            val utils = loader.loadClass("com.android.settings.accounts.XiaomiAccountUtils")
            val context = loader.loadClass("com.android.settings.BaseSettingsController")
                .getDeclaredField("mContext").apply { isAccessible = true }
            val hint = utils.getDeclaredMethod("getValidAccountLoginHint", Context::class.java)
            val instance = utils.getDeclaredMethod("getInstance", Context::class.java)
            val avatar = utils.getDeclaredMethod("getXiaomiAccountAvatar")
            if (hint.returnType != String::class.java || instance.returnType != utils ||
                avatar.returnType != Bitmap::class.java || !Modifier.isStatic(hint.modifiers) ||
                !Modifier.isStatic(instance.modifiers) || Modifier.isStatic(avatar.modifiers)
            ) return

            fun resource(type: String, name: String): Int =
                loader.loadClass("com.android.settings.R\$$type").getDeclaredField(name).getInt(null)

            val summaryColor = resource("color", "account_info_summary")
            val summaryText = resource("string", "login_account_summary_temp")
            val imageSize = resource("dimen", "header_icon_xiaomi_account_size")
            val main = Looper.getMainLooper()
            val state = AccountRow()

            fun observe(name: String, type: Class<out View>, marker: String, equal: (View, Context) -> Boolean) {
                val field = owner.getDeclaredField("m$name").apply { isAccessible = true }
                val setter = owner.getDeclaredMethod("set$name", Boolean::class.javaPrimitiveType!!)
                if (field.type != type || setter.returnType != Void.TYPE || !Modifier.isPrivate(setter.modifiers) ||
                    Modifier.isStatic(setter.modifiers)) return
                module.hook(setter).setExceptionMode(ExceptionMode.PROTECTIVE)
                    .setId("settings:home-account-$name").intercept { chain ->
                        val loggedIn = chain.getArg(0) == true
                        if (Looper.myLooper() !== main || !loggedIn || (binding.active && type != ImageView::class.java))
                            return@intercept chain.proceed()
                        val view = runCatching { field.get(chain.thisObject) as? View }.getOrNull()
                            ?: return@intercept chain.proceed()
                        if (view.javaClass != type || !BackgroundApplier.isSettingsHomeHost(view.context) ||
                            !BackgroundApplier.isSecondaryReadabilityContext(view.context) ||
                            !BackgroundApplier.settingsMenuGlassEnabled()
                        ) return@intercept chain.proceed()
                        val keep = AccountRow.refresh(loggedIn, binding.active, view.isAttachedToWindow) &&
                            view.isLaidOut && runCatching {
                                equal(view, context.get(chain.thisObject) as Context)
                            }.getOrDefault(false)
                        if (keep) {
                            if (Trace.isEnabled()) {
                                Trace.beginSection(marker)
                                Trace.endSection()
                            }
                            return@intercept null
                        }
                        val result = chain.proceed()
                        if (view is ImageView) {
                            val bitmap = (view.drawable as? BitmapDrawable)?.bitmap
                            if (bitmap != null && !bitmap.isRecycled)
                                state.delivered(view, bitmap, bitmap.generationId)
                        }
                        result
                    }
            }

            observe("Summary", TextView::class.java, "HBG.keepSummary") { view, ctx ->
                val label = view as TextView
                if (label.id != android.R.id.summary || label.visibility != View.VISIBLE ||
                    label.layout == null || label.filters.isNotEmpty() || label.transformationMethod != null ||
                    label.textColors.isStateful) return@observe false
                val expected = hint.invoke(null, ctx) as String? ?: ctx.resources.getText(summaryText)
                AccountRow.summary(label.text, expected, label.currentTextColor, ctx.resources.getColor(summaryColor, null))
            }
            observe("RightValue", TextView::class.java, "HBG.keepRight") { view, _ ->
                val right = view as TextView
                right.filters.isEmpty() && right.transformationMethod == null &&
                    AccountRow.right(right.text, right.visibility == View.INVISIBLE)
            }
            observe("Icon", ImageView::class.java, "HBG.keepIcon") { view, ctx ->
                val icon = view as ImageView
                if (icon.id != android.R.id.icon || icon.visibility != View.VISIBLE ||
                    icon.colorFilter != null || icon.imageTintList != null) return@observe false
                val drawable = icon.drawable as? BitmapDrawable ?: return@observe false
                if (drawable.javaClass != BitmapDrawable::class.java) return@observe false
                val shown = drawable.bitmap ?: return@observe false
                val next = avatar.invoke(instance.invoke(null, ctx)) as? Bitmap ?: return@observe false
                if (shown.isRecycled || next.isRecycled || shown.config != Bitmap.Config.ARGB_8888 ||
                    next.config != shown.config || shown.density != next.density || shown.colorSpace != next.colorSpace ||
                    shown.hasAlpha() != next.hasAlpha() || shown.isPremultiplied != next.isPremultiplied ||
                    !AccountRow.size(shown.width, shown.height, next.width, next.height,
                        icon.resources.getDimensionPixelSize(imageSize))
                ) return@observe false
                // Re-decoding an identical avatar should not result in another texture upload.
                // No readback of hardware bitmaps or copy of account data.
                if (shown === next) !shown.isMutable || state.unchanged(icon, shown, shown.generationId)
                else shown.sameAs(next)
            }
        }.onFailure {
            HookRuntime.log("[HyperBackground] Settings home: native account fields on unsupported layout")
        }
    }
}
