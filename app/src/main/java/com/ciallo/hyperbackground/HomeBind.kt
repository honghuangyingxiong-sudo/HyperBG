package com.ciallo.hyperbackground

/**
 * Main thread only. A controller may refresh from setStatusView before the
 * adapter supplies all four row views. Merge just these intermediate requests.
 * No account values, activity or controller survive the current adapter call.
 */
internal class HomeBind {
    private var depth = 0
    private var statusDepth = 0
    private var status: Any? = null
    private var pending: Any? = null
    val active get() = depth == 1

    fun begin() { depth++ }

    fun enterStatus(controller: Any) {
        if (++statusDepth == 1) status = controller
    }

    fun leaveStatus() {
        if (--statusDepth == 0) status = null
    }

    fun defer(controller: Any): Boolean {
        if (!active) return false
        if (statusDepth == 1 && status === controller &&
            (pending == null || pending === controller)
        ) {
            pending = controller
            return true
        }
        // A real update, normally from setUpTextView, satisfies the pending one.
        if (pending === controller) pending = null
        return false
    }

    fun finish(): Any? {
        if (depth == 0 || --depth != 0) return null
        val fallback = pending
        pending = null
        status = null
        statusDepth = 0
        return fallback
    }
}
