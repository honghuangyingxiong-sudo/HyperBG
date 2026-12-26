package com.ciallo.hyperbackground.dynamic.search

import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Resolve once before installing either interception. Never guess between two void(View) methods. */
internal class SearchMaterialMethods private constructor(
    val apply: Method, val clear: Method, val enabled: Method, val compact: Boolean,
) {
    companion object {
        fun resolve(type: Class<*>, view: Class<*>, host: String?): SearchMaterialMethods? {
            fun bind(applyName: String, clearName: String, enabledName: String, compact: Boolean) =
                runCatching {
                    val set = type.getDeclaredMethod(applyName, view)
                    val reset = type.getDeclaredMethod(clearName, view)
                    val enabled = type.getMethod(enabledName)
                    if (enabled.returnType != Boolean::class.javaPrimitiveType ||
                        Modifier.isStatic(enabled.modifiers)) return@runCatching null
                    for (method in arrayOf(set, reset)) {
                        if (method.returnType != Void.TYPE || Modifier.isStatic(method.modifiers) ||
                            (compact && !Modifier.isPrivate(method.modifiers))) return@runCatching null
                        method.isAccessible = true
                    }
                    enabled.isAccessible = true
                    SearchMaterialMethods(set, reset, enabled, compact)
                }.getOrNull()

            bind("applyMaterialEffects", "clearMaterialEffects", "isMaterialEnabled", false)?.let { return it }
            // Confirmed in MiBugReport 18.0.5.3 and MiLink 18.2.5.0. Check the full member group.
            if (host != "com.miui.bugreport" && host != "com.milink.service") return null
            return bind("e", "i", "l", true)
        }
    }
}
