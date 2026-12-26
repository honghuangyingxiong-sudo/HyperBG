package com.ciallo.hyperbackground.ui.pages

import com.ciallo.hyperbackground.diagnostics.DiagnosticLog

// Only LSPosed-reported, in-scope app processes are eligible. Display aliases
// (e.g. ":other") must never replace the real process name during validation.
private val processPattern = Regex("[A-Za-z0-9_.]+(:[A-Za-z0-9_.-]+)?")
private val sensitiveOwners = setOf(
    "com.android.phone", "com.android.systemui", "miui.systemui.plugin", "com.miui.home",
    "com.android.mms", "com.android.deskclock", "com.miui.securitycenter", "com.miui.securitycore",
    "com.miui.powerkeeper", "com.android.updater", "com.miui.aod", "com.miui.backup",
    "com.miui.cloudbackup", "com.miui.huanji", "com.miui.cloudservice", "com.xiaomi.account",
    "com.android.soundrecorder", "com.miui.audiomonitor", "com.android.providers.downloads.ui"
)

internal data class ScopeProcess(
    val process: String, val pid: Int, val uid: Int, val code: Long, val state: String
) {
    val owner get() = DiagnosticLog.owner(process)
    val sensitive get() = owner in sensitiveOwners
    fun outdated(installed: Long) = code in 1L until installed || state == "STALE"

    fun valid(): Boolean = pid > 1 && uid >= 1000 && process.length <= 180 &&
        processPattern.matches(process) && owner != null && owner != "com.ciallo.hyperbackground" &&
        (state == "STALE" || state == "UP_TO_DATE" || state == "FAILED")

    // The root prompt may outlive a process. Recheck identity in the same
    // shell immediately before signalling, without relying on package prefixes.
    fun command(includeSensitive: Boolean): String? {
        if (!valid() || (sensitive && !includeSensitive)) return null
        val phoneCheck = if (owner == "com.android.phone") {
            // Fail closed on incomplete output, a call, or unknown SIM state.
            """(set -o pipefail || exit 42; dumpsys telephony.registry | awk -F= '/^[[:space:]]*mCallState=/ {n++; if ($2 !~ /^0[[:space:]]*$/) busy=1} END {exit !(n==2 && !busy)}') || exit 42; """
        } else ""
        return phoneCheck +
            """[ "$(awk '/^Uid:/{print $2}' /proc/$pid/status)" = "$uid" ] || exit 43; """ +
            """[ "$(tr '\000' '\n' < /proc/$pid/cmdline | head -n 1)" = "$process" ] || exit 43; """ +
            "kill -9 $pid"
    }
}

internal fun scopeCandidates(
    rows: List<ScopeProcess>, scope: Set<String>, disabled: Set<String>, user: Int, installed: Long,
): List<ScopeProcess> = rows.distinct().groupBy { it.pid }.values.mapNotNull { it.singleOrNull() }.filter {
    it.valid() && it.uid / 100000 == user && it.owner in scope && it.owner !in disabled && it.code in 1L..installed
}.sortedWith(compareBy<ScopeProcess>({ !it.outdated(installed) }, { it.sensitive }, { it.process }))
