package com.ciallo.hyperbackground

import com.ciallo.hyperbackground.diagnostics.DiagnosticLog
import com.ciallo.hyperbackground.ui.pages.ScopeProcess
import com.ciallo.hyperbackground.ui.pages.scopeCandidates
import org.junit.Assert.*
import org.junit.Test

class RetiredScopeTest {
    private val legacy = listOf("com.miui.gallery", "com.hyper.gallery.plugin", "com.miui.mediaeditor")

    @Test fun oldSelectionsCannotFallThroughToGenericHooks() {
        for (pkg in legacy) {
            assertTrue(isRetiredScope(pkg))
            assertFalse(acceptsBackgroundHooks(pkg))
        }
        for (pkg in listOf("com.android.systemui", "miui.systemui.plugin", "com.android.camera")) {
            assertFalse(isRetiredScope(pkg))
            assertFalse(acceptsBackgroundHooks(pkg))
        }
        for (pkg in listOf("com.android.settings", "com.android.mms", "com.android.phone", "org.example.app")) {
            assertFalse(isRetiredScope(pkg))
            assertTrue(acceptsBackgroundHooks(pkg))
        }
    }

    @Test fun staleFrameworkSelectionsCannotBecomeRestartTargets() {
        val rows = legacy.mapIndexed { i, name -> ScopeProcess(name, 5000+i, 10123+i, 172, "STALE") }
        assertTrue(scopeCandidates(rows, legacy.toSet(), emptySet(), 0, 173).isEmpty())
    }

    @Test fun diagnosticsIgnoreRetiredAppsAndTheirProcesses() {
        for (pkg in legacy) {
            assertNull(DiagnosticLog.owner(pkg))
            assertNull(DiagnosticLog.owner("$pkg:remote"))
        }
        assertEquals("com.android.deskclock", DiagnosticLog.owner("com.android.deskclock"))
        assertEquals("com.android.settings", DiagnosticLog.owner("com.android.settings:ui"))
    }
}
