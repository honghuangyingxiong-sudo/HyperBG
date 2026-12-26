package com.ciallo.hyperbackground.ui

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModuleBackgroundKeyTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun randomImageBecomesAvailableOnNextResumeOnce() {
        val state = PageImageRefresh()
        assertFalse(state.consumeReady())
        state.fetching = true
        assertFalse(state.consumeReady())
        assertTrue(state.fetching)
        state.finished(null)
        assertFalse(state.fetching)
        assertTrue(state.consumeReady())
        assertFalse(state.consumeReady())
        state.fetching = true
        state.finished("offline")
        assertFalse(state.fetching)
        assertFalse(state.consumeReady())
    }

    @Test fun sameMediaKeepsItsIdentityUntilCleared() {
        val image = folder.newFile("background")
        image.writeText("gif")
        val before = moduleBackgroundKey(image)
        assertNotNull(before)
        assertEquals(before, moduleBackgroundKey(image))
        assertTrue(image.delete())
        assertNull(moduleBackgroundKey(image))
    }

    @Test fun sameLengthReplacementWithinOneTimestampChangesIdentity() {
        val image = folder.newFile("background")
        val next = folder.newFile("background.tmp")
        image.writeText("old")
        next.writeText("new")
        val timestamp = Files.getLastModifiedTime(image.toPath())
        // Providers without file keys (Windows) use the replacement's creation time.
        Files.getFileAttributeView(next.toPath(), BasicFileAttributeView::class.java)
            .setTimes(timestamp, null, FileTime.fromMillis(timestamp.toMillis() - 5000))
        val before = moduleBackgroundKey(image)
        Files.move(next.toPath(), image.toPath(), StandardCopyOption.REPLACE_EXISTING)
        assertEquals(timestamp, Files.getLastModifiedTime(image.toPath()))
        assertNotEquals(before, moduleBackgroundKey(image))
    }

    @Test fun manualAndRandomImagesWithSameDateDoNotShareADecoder() {
        val manual = folder.newFile("manual")
        val random = folder.newFile("random")
        manual.writeText("pic")
        random.writeText("gif")
        Files.setLastModifiedTime(random.toPath(), Files.getLastModifiedTime(manual.toPath()))
        assertNotEquals(moduleBackgroundKey(manual), moduleBackgroundKey(random))
    }
}
