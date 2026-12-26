package com.ciallo.hyperbackground

import org.junit.Assert.*
import org.junit.Test

class AccountRowTest {
    @Test fun summaryRequiresSamePlainTextAndColor() {
        assertTrue(AccountRow.summary("cloud", "cloud", 7, 7))
        assertFalse(AccountRow.summary("cloud", "security", 7, 7))
        assertFalse(AccountRow.summary("cloud", "cloud", 7, 8))
        assertFalse(AccountRow.summary("", "", 7, 7))
        assertFalse(AccountRow.summary(StringBuilder("cloud"), "cloud", 7, 7))
        assertFalse(AccountRow.summary("cloud", StringBuilder("cloud"), 7, 7))
    }
    @Test fun rightOnlyWhenInvisibleAndPlainEmpty() {
        assertTrue(AccountRow.right("", true))
        assertFalse(AccountRow.right("", false))
        assertFalse(AccountRow.right("!", true))
        assertFalse(AccountRow.right(StringBuilder(), true))
    }
    @Test fun normalRefreshOnly() {
        assertTrue(AccountRow.refresh(true, false, true))
        assertFalse(AccountRow.refresh(false, false, true))
        assertFalse(AccountRow.refresh(true, true, true))
        assertFalse(AccountRow.refresh(true, false, false))
    }
    @Test fun smallMatchingAvatarOnly() {
        assertTrue(AccountRow.size(102, 102, 102, 102, 102))
        assertFalse(AccountRow.size(102, 102, 102, 101, 102))
        assertFalse(AccountRow.size(102, 102, 102, 102, 96))
        assertFalse(AccountRow.size(102, 102, 90, 102, 102))
        assertFalse(AccountRow.size(512, 512, 512, 512, 512))
        assertFalse(AccountRow.size(0, 0, 0, 0, 0))
    }
    @Test fun mutableAliasRequiresLastDeliveredGeneration() {
        val state = AccountRow()
        val view = Any()
        val bitmap = Any()
        assertFalse(state.unchanged(view, bitmap, 1))
        state.delivered(view, bitmap, 1)
        assertTrue(state.unchanged(view, bitmap, 1))
        assertFalse(state.unchanged(view, bitmap, 2))
        assertFalse(state.unchanged(view, Any(), 1))
        assertFalse(state.unchanged(Any(), bitmap, 1))
    }
}
