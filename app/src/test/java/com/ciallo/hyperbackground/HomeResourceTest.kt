package com.ciallo.hyperbackground

import org.junit.Assert.*
import org.junit.Test

class HomeResourceTest {
    @Test fun sharesResolvedNamesButNeverAcrossDifferentResourcesOrAfterFailure() {
        val cache = HomeResourceNames()
        val a = Any()
        val b = Any()
        var calls = 0
        repeat(5) {
            assertTrue(cache.lookup(a, 42) { calls++; "inputArea" }!!.search)
        }
        assertEquals(1, calls)
        assertNull(cache.lookup(a, 51) { null })
        assertTrue(cache.lookup(a, 51) { "search_mode_stub" }!!.search)
        assertFalse(cache.lookup(b, 42) { "list" }!!.search)
        assertEquals("header_view", cache.lookup(a, 42) { "header_view" }!!.name)
    }
}
