package com.ciallo.hyperbackground

import com.ciallo.hyperbackground.ui.pages.*
import org.junit.Assert.*
import org.junit.Test

class ScopeRestartTest {
    private val settings = "com.android.settings"
    private val phone = "com.android.phone"
    private val security = "com.miui.securitycenter"
    private val item = ScopeProcess(settings, 1234, 1000, 167, "STALE")
    private val scope = setOf(settings, phone, security, "com.miui.home", "com.android.systemui", "com.ciallo.hyperbackground")

    private fun list(vararg rows: ScopeProcess, off: Set<String> = emptySet()) =
        scopeCandidates(rows.toList(), scope, off, 0, 168)

    @Test fun excludesUnknownDisabledForeignAndUnsafeRecords() {
        assertTrue(list(item, off = setOf(settings)).isEmpty())
        for (name in listOf("com.miui.notes", "com.ciallo.hyperbackground", "android", "com.android.settings.fake",
                "$settings:ui;touch", "$settings:ui\n", "$settings:", "system_server")) {
            assertTrue(name, list(item.copy(process = name)).isEmpty())
        }
        assertTrue(list(item.copy(pid=1), item.copy(uid=101000), item.copy(uid=0),
            item.copy(state="RELOADING"), item.copy(code=0), item.copy(code=169)).isEmpty())
    }

    @Test fun keepsStaleProcessDistinctFromCurrentSiblingAndOrdersOldFirst() {
        val old = item.copy(process="$security.power", pid=2345, code=164)
        val current = old.copy(process="$security:other", pid=2346, code=168, state="UP_TO_DATE")
        val found = list(current, old, old)
        assertEquals(listOf(old, current), found)
        assertEquals(security, old.owner)
        assertTrue(old.outdated(168))
        assertFalse(current.outdated(168))
        assertFalse(item.copy(pid=9999) in list(item))
    }

    @Test fun uncertainIdentitiesAreNotSelectable() {
        assertTrue(list(item, item.copy(code=165)).isEmpty())
        assertTrue(list(item, item.copy(state="RELOADING")).isEmpty())
        assertEquals(listOf(item), list(item, item))
    }

    @Test fun sensitiveProcessesAreNeverOrdinaryTargets() {
        for (pkg in listOf(phone, "com.miui.home", "com.android.systemui", "miui.systemui.plugin")) {
            assertTrue(item.copy(process=pkg).sensitive)
        }
        assertFalse(item.sensitive)
        assertFalse(item.command(false).orEmpty().contains("force-stop"))
        assertNull(item.copy(process=phone).command(false))
        assertNull(item.copy(process="com.android.settings:evil;id").command(true))
        val cmd = item.command(false)!!
        assertTrue(cmd.contains("/proc/1234/cmdline") && cmd.contains("/proc/1234/status"))
        assertFalse(cmd.contains("pkill"))
        assertTrue(item.copy(process=phone).command(true)!!.contains("mCallState"))
    }
}
