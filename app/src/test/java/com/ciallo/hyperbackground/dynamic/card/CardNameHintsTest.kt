package com.ciallo.hyperbackground.dynamic.card

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.Executors

class CardNameHintsTest {
    private fun check(name: String, expected: Int) {
        assertEquals(name, expected, CardNameHints.portable(name))
        assertEquals(name, expected, CardNameHints.flags(name))
    }

    @Test fun badgeBlocksClassesButDoesNotExcludeTheNotificationCardId() {
        check("show_app_badge_card", 1)
        check("BadgeCardView", 5)
        check("badge_Icon", 3)
        check("view_high_light_root", 0)
    }

    @Test fun classAndShapeHintsCanOverlap() {
        check("miuix.smooth.SmoothFrameLayout", 4)
        check("androidx.cardview.widget.CardView", 4)
        check("RoundRect", 8)
        check("ROUNDRECTDrawable", 12)
        check("RoundedRectDrawable", 0)
        check("RoundRectDrawableButton", 15)
        check("开关_Progress", 3)
        check("", 0)
    }

    @Test fun cacheMatchesTheWholeNameEvenForHashCollisions() {
        // Same String.hashCode(), different shapes.
        repeat(3) {
            check("RoundRect", 8)
            check("SPundRect", 0)
        }
    }

    @Test fun concurrentEvictionKeepsClassAndResourceRulesIndependent() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val jobs = List(4) { worker ->
                pool.submit {
                    repeat(384) { i ->
                        val index = if (worker % 2 == 0) i else 383 - i
                        assertEquals(1, CardNameHints.flags("badge_$index"))
                        assertEquals(3, CardNameHints.flags("seekBAR_$index"))
                        assertEquals(4, CardNameHints.flags("CardView$index"))
                    }
                }
            }
            jobs.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }
}
