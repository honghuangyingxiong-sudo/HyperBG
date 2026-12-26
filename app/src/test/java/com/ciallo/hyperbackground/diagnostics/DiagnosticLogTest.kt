package com.ciallo.hyperbackground.diagnostics

import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Test

class DiagnosticLogTest {
    private fun line(message: String, pkg: String = "com.android.settings", level: String = "I") =
        "[ 2026-12-21T02:26:16.599     1000: 32412: 32412 $level/LSPosedFramework ] " +
            "($pkg)[com.ciallo.hyperbackground,HyperBackground,opaque,0,1] $message"

    private fun parse(vararg lines: String) = DiagnosticLog.events(lines.asSequence(), true)

    @Test fun largeBatchKeepsVersionAndDedupAcrossMidnightWhileDroppingInvalidRows() {
        fun at(stamp: String, text: String = "source-missing private") =
            line(text).replace("2026-12-21T02:26:16.599", stamp)
        val rows = listOf(
            at("2024-02-29T23:59:59.998999", "Injected package=com.android.settings version=1.4.92"),
            at("2024-02-29T23:59:59.999123"),
            at("2024-03-01T00:00:00.001999"),
            at("2024-03-01T00:00:00.002000"),
            at("2024-02-30T23:59:59.000000")
        )
        val result = parse(*List(96) { rows.reversed() }.flatten().toTypedArray())
        assertEquals(3, result.size)
        assertTrue(result.first().endsWith("INJECTED\t1.4.92"))
        assertTrue(result[1].startsWith("2024-02-29T23:59:59.999123\t"))
        assertTrue(result[2].startsWith("2024-03-01T00:00:00.002000\t"))
        assertTrue(result.drop(1).all { it.endsWith("MISSING_SOURCE\tv=1.4.92") })
    }

    @Test fun logcatLeapDayUsesSyntheticYearAndLimitsOutputToLast300() {
        val batch = (0..329).asSequence().map {
            "02-29 01:02:03.004 W/HyperBackground( $it): source-missing private"
        }
        val out = DiagnosticLog.events(batch, false)
        assertEquals(300, out.size)
        assertTrue(out.first().startsWith("02-29 01:02:03.004\t30\t"))
        assertTrue(out.last().startsWith("02-29 01:02:03.004\t329\t"))
    }

    @Test fun mapsAndDeduplicatesPageRecords() {
        val skip = "skip com.android.settings.MiuiSoundSettingsActivity"
        val hit = "applied host=miuix.foo root=frame topBar=transparent activity=com.android.phone.settings.MobileNetworkSettings"
        val logs = parse(line("[HyperBackground] com.android.settings $skip"),line(skip),
            line(hit,"com.android.phone"),line(hit,"com.android.phone"))
        assertEquals(2, logs.size)
        assertTrue(logs[0].contains("SKIP\tcom.android.settings.MiuiSoundSettingsActivity"))
        assertTrue(logs[1].contains("APPLIED\tcom.android.phone.settings.MobileNetworkSettings"))
    }

    @Test fun keepsInjectedVersionAndProcess() {
        val out = parse(line("Injected package=com.milink.service version=1.4.81-二改by小菜小菜","com.milink.service:ui")).single()
        assertTrue(out.contains("com.milink.service:ui"))
        assertTrue(out.contains("INJECTED\t1.4.81"))
        assertFalse(out.contains("小菜"))
    }

    @Test fun rejectsUnrelatedHostsModulesAndLongLines() {
        val raw = line("source-missing remote-file=secret")
        assertTrue(parse(raw.replace("com.ciallo.hyperbackground,", "com.other,"),
            raw.replace("com.android.settings", "com.example.personal"), raw+"x".repeat(4096),
            "unknown $raw", "    at com.example.hidden").isEmpty())
    }

    @Test fun neverCopiesPayloadPathsOrIds() {
        val out = parse(line("source-missing remote-file=/sdcard/DCIM/secret.jpg"),
            line("applyLayer/global failed: java.lang.IllegalStateException: token=secret id=10000000000",level="E"),
            line("skip com.android.settings.Person10000000000"),
            line("Dynamic search material hook unavailable: content://secret",level="W"),
            line("Injected package=com.android.settings version=1.4.81-secret"))
            .joinToString()
        for (s in listOf("secret","10000000000","/sdcard","token","content://")) assertFalse(s,out.contains(s))
        for (s in listOf("MISSING_SOURCE","IllegalStateException","SEARCH_UNAVAILABLE")) assertTrue(s,out.contains(s))
    }

    @Test fun limitsOutputAndKeepsNewest() {
        val logs = DiagnosticLog.events((0..700).asSequence().map {line("Injected package=com.android.settings version=1.2.$it")}, true)
        assertEquals(300, logs.size)
        assertTrue(logs.last().endsWith("1.2.700"))
    }

    @Test fun appLogsAreFilteredIndependently() {
        val raw = "12-21 02:26:16.599 D/HyperBackground( 3921): Xposed service bound api=102"
        val out = DiagnosticLog.events(sequenceOf(raw,raw.replace("HyperBackground","Other"),"sensitive"),false)
        assertEquals(1, out.size)
        assertTrue(out.single().contains("SERVICE_BOUND"))
        assertTrue(parse(raw).isEmpty())
    }

    @Test fun emptyZipRemainsReadableAndUseful() {
        val bytes = ByteArrayOutputStream()
        DiagnosticLog.writeZip(bytes,"诊断记录",emptyList(),emptyList())
        val contents=mutableMapOf<String,String>()
        ZipInputStream(bytes.toByteArray().inputStream()).use { zin ->
            while (true) {
                val entry=zin.nextEntry ?: break
                contents[entry.name] = zin.readBytes().decodeToString()
            }
        }
        assertEquals(setOf("summary.txt","hooks.tsv","logcat.tsv"),contents.keys)
        assertTrue(contents.getValue("summary.txt").contains("诊断记录"))
        assertTrue(contents.getValue("hooks.tsv").contains("event"))
    }

    @Test fun resolvesExactAliasesWithoutExposingUnrelatedProcesses() {
        val aliases = mapOf(
            "com.milink.runtime" to "com.milink.service",
            "com.miui.securitycenter.remote" to "com.miui.securitycenter",
            "com.miui.securitycenter.cache" to "com.miui.securitycenter",
            "com.miui.securitycore.remote" to "com.miui.securitycore",
            "com.miui.securitycenter.power" to "com.miui.securitycenter"
        )
        for ((process, owner) in aliases) {
            val raw = line("[HyperBackground] $owner skip com.android.settings.SubSettings", process)
            assertEquals(owner, DiagnosticLog.owner(process))
            assertTrue(parse(raw).single().contains("\t$process\tI\tHyperBackground\tSKIP\t"))
            assertTrue(parse(line("PopupView hook unavailable", process, "W")).single().contains("UNAVAILABLE"))
            assertTrue(parse(raw.replace(process, "$process.extra"), raw.replace(process, "$process:unknown")).isEmpty())
        }
    }

    @Test fun keepsOnlyAllowedSkipReasons() {
        val name = "com.android.settings.MiuiSettings"
        for (reason in listOf("HOME_CHANNEL","GLASS_OFF","WALLPAPER_OFF","APP_DISABLED","COMPONENT_OFF",
            "TRANSIENT","DEVICE_PAGE","PAGE_FILTER","DEDICATED_CHANNEL")) {
            assertTrue(parse(line("skip $name reason=$reason")).single().endsWith("$name reason=$reason"))
        }
        for (reason in listOf("PRIVATE","HOME_CHANNEL token=secret","MyPrivateException","GLASS_OFF\tsecret")) {
            assertTrue(parse(line("skip $name reason=$reason")).single().endsWith("\t$name"))
        }
    }

    @Test fun keepsSeparatePopupControlsInTheSameMillisecond() {
        val controls = listOf("PopupView","MIUIX drop-down popup","HyperPopupWindow","DialogParentPanel2","MIUIX list popup")
        val rows = controls.map { line("$it hook unavailable",level="W").replace(",HyperBackground,",",HyperBackgroundCards,") }
        val result = DiagnosticLog.events((rows + rows).asSequence(), true)
        assertEquals(5, result.map { it.substringAfterLast('\t') }.toSet().size)
        assertTrue(result.all { it.contains("\tUNAVAILABLE\t") && it.split('\t').size == 7 })
    }

    @Test fun mergesOnlyNearDuplicatesAcrossSeconds() {
        val msg = "skip com.android.settings.SubSettings"
        val a = line("[HyperBackground] com.android.settings $msg").replace("16.599","16.999")
        val b = line(msg).replace("16.599","17.001")
        val different = b.replace("SubSettings","DisplaySettings")
        val later = b.replace("17.001","18.001")
        assertEquals(4, parse(b, different, later, a, b.replace("32412","32413")).size)
    }

    @Test fun attributesVersionsOnlyAfterMatchingInjectionAndResetsOnUpgrade() {
        val inject = line("Injected package=com.android.settings version=1.4.81-private")
        val skip = line("skip com.android.settings.SubSettings reason=DEVICE_PAGE")
        val result = parse(skip.replace(".599",".599999"), inject, skip.replace(".599",".580"),
            skip.replace("32412","7777"), skip.replace("com.android.settings)", "com.android.phone)"),
            inject.replace("81-private", "82-other").replace(".599",".620"), skip.replace(".599",".650"))
        assertEquals(7, result.size)
        assertTrue(result.first().endsWith("DEVICE_PAGE"))
        assertEquals(1, result.count { it.endsWith("v=1.4.81") })
        assertTrue(result.last().endsWith("v=1.4.82"))
        assertTrue(result.none { it.contains("private") || it.contains("other") || it.split('\t').size != 7 })
    }

    @Test fun retainsOnlyKnownExceptionsAndNeverRawWarningText() {
        val warnings = parse(line("PopupView hook unavailable: java.lang.ClassNotFoundException: /private/file", level="W"),
            line("Could not hook PopupWindow.showAtLocation: com.example.PrivateLabelException: secret", level="W"),
            line("Could not hook PopupWindow.showAsDropDown: secret", level="W"))
        assertEquals(3, warnings.size)
        assertTrue(warnings.first().contains("ClassNotFoundException"))
        assertTrue(warnings.none { it.contains("Private") || it.contains("secret") || it.contains("/private") })
    }

    private enum class TestState { LOADED; override fun toString() = "custom display" }

    @Test fun readsEnumNamesWithoutPrintingArbitraryDisplayValues() {
        assertEquals("LOADED", DiagnosticLog.targetState(TestState.LOADED))
        assertEquals("2", DiagnosticLog.targetState(2))
        assertEquals("未知", DiagnosticLog.targetState("secret"))
    }

    @Test fun summarizesOnlyVersionsObservedForTheReportedProcess() {
        val inject = line("Injected package=com.milink.service version=1.4.81-private", "com.milink.runtime")
        val rows = parse(inject, inject.replace("81-private","82-next"), inject,
            line("skip com.miui.circulate.world.ui.connectivitysettings.ConnectivityActivity", "com.milink.runtime"),
            line("skip com.android.settings.SubSettings"))
        assertTrue(rows.any { it.endsWith("Activity v=1.4.82") })
        val summary = DiagnosticLog.injectionHistory(rows).single()
        assertTrue(summary.contains("com.milink.runtime") && summary.contains("32412"))
        assertTrue(summary.contains("1.4.81") && summary.contains("1.4.82"))
        assertFalse(summary.contains("private"))
        assertTrue(DiagnosticLog.injectionHistory(emptyList()).isEmpty())
    }

    @Test fun distinguishesHookInstallationRoutesWithoutCopyingTheirPayloads() {
        val routes = listOf("PopupView compatibility", "MIUIX drop-down popup compatibility", "HyperPopupWindow compatibility",
            "floating bar compatibility", "search material compatibility", "search material native",
            "search owner fallback", "top bar compatibility")
        val logs = DiagnosticLog.events(routes.asSequence().map { line("Installed $it token=private") }, true)
        assertEquals(routes.size, logs.size)
        assertTrue(logs.all { it.contains("\tHOOK_INSTALLED\t") && !it.contains("private") })
        assertTrue(parse(line("Native top bar: primary-only token=private")).single().endsWith("\tNATIVE_BAR\tPRIMARY_ONLY"))
        assertTrue(parse(line("Native popup: primary-only token=private")).single().endsWith("\tNATIVE_POPUP\tPRIMARY_ONLY"))
    }

    @Test fun retainsTheNineteenHistoricalControlWarningsAcrossBothSources() {
        val group = listOf("MIUIX drop-down popup hook unavailable", "HyperPopupWindow hook unavailable",
            "Dynamic floating bar hook unavailable", "Dynamic search material hook unavailable")
        val messages = buildList {
            for (pkg in listOf("com.miui.bugreport", "com.milink.service", "com.milink.runtime")) {
                for (message in group) add(line(message, pkg, "W"))
            }
            val buttons = "ActionButtonFloatingState unavailable; keeping native button state"
            for (i in 1..3) {
                add(line(buttons, "com.android.phone", "W").replace("32412", "3200$i"))
                if (i < 3) add(line(group.last(), "com.android.phone", "W").replace("32412", "3200$i"))
            }
            add(line(buttons, "com.android.quicksearchbox", "W"))
            add(line("Action bar mask is ambiguous; leaving native bar intact", "com.android.quicksearchbox", "W"))
        }
        val events = DiagnosticLog.events((messages + messages).asSequence(), true)
        assertEquals(19, events.size)
        assertEquals(4, events.count { it.contains("\tcom.milink.runtime\t") })
    }
}
