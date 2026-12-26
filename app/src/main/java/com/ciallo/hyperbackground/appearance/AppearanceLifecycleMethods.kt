package com.ciallo.hyperbackground.appearance

import java.lang.reflect.Method

/** Scoped to one installation so shared activity ancestors are scanned only once. */
internal class AppearanceLifecycleMethods {
    private val byType = HashMap<Class<*>, List<Method>>()

    fun forType(type: Class<*>, declared: Array<Method>? = null): List<Method> {
        if (type == Any::class.java) return emptyList()
        return byType.getOrPut(type) {
            val own = (declared ?: type.declaredMethods).filter { method ->
                when (method.name) {
                    "onCreate" -> method.parameterCount == 1
                    "onResume", "onStop", "onDestroy" -> method.parameterCount == 0
                    else -> false
                }
            }
            val inherited = type.superclass?.let { forType(it) }.orEmpty()
            // Preserve vendor onCreate overloads and prefer the nearest override.
            if (own.isEmpty()) inherited else (own + inherited).distinctBy { method ->
                if (method.name == "onCreate") "onCreate:" + method.parameterTypes[0].name
                else method.name
            }
        }
    }
}
