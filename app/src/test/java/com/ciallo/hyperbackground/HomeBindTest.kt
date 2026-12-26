package com.ciallo.hyperbackground

import org.junit.Assert.*
import org.junit.Test

class HomeBindTest {
    private val binding = HomeBind()
    private val controller = Any()

    @Test fun repeatedStatusDuringOneRowStillRunsTheFinalAndAsyncUpdates() {
        assertFalse(binding.defer(controller))
        binding.begin()
        repeat(2) {
            binding.enterStatus(controller)
            try { assertTrue(binding.defer(controller)) } finally { binding.leaveStatus() }
        }
        assertFalse(binding.defer(controller))
        assertNull(binding.finish())
        assertFalse(binding.defer(controller))
    }

    @Test fun flushIfAdapterEndsWithoutFinalUpdateAndForgetEverything() {
        binding.begin()
        binding.enterStatus(controller)
        assertTrue(binding.defer(controller))
        assertSame(controller, binding.finish())
        assertFalse(binding.active)
        assertFalse(binding.defer(controller))
        assertNull(binding.finish())
    }

    @Test fun neverSwallowDifferentControllersOrNestedBindings() {
        val other = Any()
        binding.begin()
        binding.enterStatus(controller)
        assertFalse(binding.defer(other))
        assertTrue(binding.defer(controller))
        binding.begin()
        assertFalse(binding.defer(controller))
        assertNull(binding.finish())
        binding.leaveStatus()
        binding.enterStatus(other)
        assertFalse(binding.defer(other))
        binding.leaveStatus()
        assertSame(controller, binding.finish())
    }

    @Test fun noStatusBatchOutsideRowBindingOrAcrossReentrantStatus() {
        assertFalse(binding.active)
        binding.begin()
        assertFalse(binding.defer(controller))
        binding.enterStatus(controller)
        binding.enterStatus(controller)
        assertFalse(binding.defer(controller))
        binding.leaveStatus()
        binding.leaveStatus()
        assertNull(binding.finish())
    }

    @Test fun searchChecksThisViewAndExactlyFiveAncestors() {
        var span = homeSearchSpan(0, true, "View")
        assertEquals(6, span)
        repeat(5) { span = homeSearchSpan(span, false, "Label") }
        assertEquals(1, span)
        assertEquals(0, homeSearchSpan(span, false, "Label"))
        assertEquals(6, homeSearchSpan(0, false, "x.SearchModeStubView"))
        assertEquals(6, homeSearchSpan(1, false, "x.SearchActionModeView"))
        assertEquals(0, homeSearchSpan(0, false, "x.SearchResults"))
    }

    @Test fun transparentOnlyOnKnownHomeContainers() {
        assertTrue(HomeResourceNames.Entry("scroll_headers").host)
        assertTrue(HomeResourceNames.Entry("header_view").host)
        assertFalse(HomeResourceNames.Entry("search_mode_stub").host)
        assertFalse(HomeResourceNames.Entry("title").host)
    }
}
