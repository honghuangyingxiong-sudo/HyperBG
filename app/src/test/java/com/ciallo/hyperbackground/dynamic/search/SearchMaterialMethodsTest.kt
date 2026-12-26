package com.ciallo.hyperbackground.dynamic.search

import org.junit.Assert.*
import org.junit.Test

class SearchMaterialMethodsTest {
    private class Child
    private class Original {
        private fun applyMaterialEffects(view: Child) = Unit
        private fun clearMaterialEffects(view: Child) = Unit
        fun isMaterialEnabled() = true
    }
    private class Short {
        private fun e(view: Child) = Unit
        private fun i(view: Child) = Unit
        fun l() = true
    }
    private class Partial {
        private fun e(view: Child) = Unit
        private fun i(view: Child) = true
        fun l() = true
    }
    private class Unrelated {
        fun e(view: Child) = Unit
        fun i(view: Child) = Unit
        fun l() = true
    }

    @Test fun officialNamesArePreferred() {
        val m = SearchMaterialMethods.resolve(Original::class.java, Child::class.java, "com.android.phone")!!
        assertEquals("applyMaterialEffects", m.apply.name)
        assertEquals("clearMaterialEffects", m.clear.name)
        assertFalse(m.compact)
    }

    @Test fun knownCompactHostsKeepBothDirections() {
        for (pkg in listOf("com.miui.bugreport", "com.milink.service")) {
            val m = SearchMaterialMethods.resolve(Short::class.java, Child::class.java, pkg)!!
            assertEquals("e",m.apply.name)
            assertEquals("i",m.clear.name)
            assertEquals(true,m.enabled.invoke(Short()))
            assertTrue(m.compact)
        }
    }

    @Test fun malformedOrUnknownHostsNeverBindShortNames() {
        val pkg = "com.milink.service"
        assertNull(SearchMaterialMethods.resolve(Partial::class.java, Child::class.java, pkg))
        assertNull(SearchMaterialMethods.resolve(Unrelated::class.java, Child::class.java, pkg))
        assertNull(SearchMaterialMethods.resolve(Short::class.java, Child::class.java, "com.android.phone"))
        assertNull(SearchMaterialMethods.resolve(Short::class.java, String::class.java, pkg))
    }
}
