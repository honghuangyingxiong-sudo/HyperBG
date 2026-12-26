package com.ciallo.hyperbackground

import org.junit.Assert.*
import org.junit.Test

class BackgroundPlaybackTest {
    @Test fun repeatedCallbacksDoNotRestartAnAnimation() {
        val playback = BackgroundPlayback<Any>()
        assertTrue(playback.resumed)
        assertFalse(playback.resume())
        assertTrue(playback.stop())
        assertFalse(playback.stop())
        assertTrue(playback.resume())
        assertFalse(playback.resume())
    }

    @Test fun resumeBeforePreparedCannotStartVideo() {
        val playback = BackgroundPlayback<Any>()
        val player = Any()
        playback.attach(player)
        playback.stop()
        playback.resume()
        assertNull(playback.preparedPlayer)
        assertTrue(playback.prepared(player))
        assertSame(player, playback.preparedPlayer)
        assertFalse(playback.prepared(player))
    }

    @Test fun preparedWhileStoppedWaitsForResume() {
        val playback = BackgroundPlayback<Any>()
        val player = Any()
        playback.attach(player)
        assertTrue(playback.stop())
        assertTrue(playback.prepared(player))
        assertFalse(playback.resumed)
        assertTrue(playback.resume())
        assertSame(player, playback.preparedPlayer)
        assertFalse(playback.resume())
    }

    @Test fun lateCallbacksCannotAffectTheReplacementPlayer() {
        val playback = BackgroundPlayback<Any>()
        val old = Any()
        val replacement = Any()
        playback.attach(old)
        playback.prepared(old)
        assertSame(old, playback.detach())
        assertNull(playback.detach())
        playback.attach(replacement)
        assertFalse(playback.isCurrent(old))
        assertFalse(playback.prepared(old))
        assertNull(playback.preparedPlayer)
        assertTrue(playback.isCurrent(replacement))
        assertTrue(playback.prepared(replacement))
        assertSame(replacement, playback.preparedPlayer)
    }

    @Test fun disposingIsTerminalAndReleasesTheCurrentPlayerOnce() {
        val playback = BackgroundPlayback<Any>()
        val player = Any()
        playback.attach(player)
        assertTrue(playback.dispose())
        assertFalse(playback.prepared(player))
        assertFalse(playback.isCurrent(player))
        assertFalse(playback.resume())
        assertFalse(playback.stop())
        assertSame(player, playback.detach())
        assertNull(playback.detach())
        assertFalse(playback.dispose())
    }
}
