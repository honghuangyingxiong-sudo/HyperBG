package com.ciallo.hyperbackground.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceLifecycleMethodsTest {
    private open class Base {
        open fun onCreate(state: String) {}
        fun onCreate(vendorState: Int) {}
        open fun onResume() {}
        fun onDestroy() {}
        fun onStart() {}
    }

    private class Home : Base() {
        override fun onCreate(state: String) {}
        fun onCreate() {}
        fun onCreate(first: Int, second: Int) {}
        override fun onResume() {}
        fun onResume(reason: Int) {}
        fun onStop() {}
        fun onDestroy(reason: String) {}
    }

    private class Secondary : Base()

    @Test fun keepsVendorOverloadsAndNearestOverrideOnly() {
        val home = Home::class.java
        val base = Base::class.java
        val methods = AppearanceLifecycleMethods().forType(home)
        val expected = setOf(
            home.getDeclaredMethod("onCreate", String::class.java),
            base.getDeclaredMethod("onCreate", Integer.TYPE),
            home.getDeclaredMethod("onResume"),
            home.getDeclaredMethod("onStop"),
            base.getDeclaredMethod("onDestroy"),
        )
        assertEquals(expected.size, methods.size)
        assertEquals(expected, methods.toSet())
    }

    @Test fun inheritedCallbacksStayIndependentAcrossHosts() {
        val lookup = AppearanceLifecycleMethods()
        val home = lookup.forType(Home::class.java)
        val secondary = lookup.forType(Secondary::class.java)
        assertEquals(Base::class.java, secondary.single { it.name == "onResume" }.declaringClass)
        assertTrue(secondary.none { it.name == "onStop" })
        assertEquals(Home::class.java, home.single { it.name == "onResume" }.declaringClass)
        assertTrue(lookup.forType(Any::class.java).isEmpty())
    }
}
