package com.ciallo.hyperbackground.util

import java.io.FileOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaTransferTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun partialNativeTransferReplaysFromZero() {
        val source = folder.newFile()
        val target = folder.newFile()
        val data = ByteArray(2_100_025) { (it % 251).toByte() }
        source.writeBytes(data)
        var tried = false
        source.inputStream().use { input ->
            FileOutputStream(target).use { output ->
                transferMedia(input, output, 4_000_000) { _, _, length ->
                    tried = true
                    assertEquals(data.size.toLong(), length)
                    output.write(byteArrayOf(51, 52, 53))
                    false
                }
            }
        }
        assertTrue(tried)
        assertArrayEquals(data, target.readBytes())
    }

    @Test fun smallMediaAvoidsJniAndOversizeStopsBeforeCopy() {
        val source = folder.newFile()
        val target = folder.newFile()
        source.writeText("abc")
        fun copy(cap: Long) = source.inputStream().use { input ->
            FileOutputStream(target).use { output ->
                transferMedia(input, output, cap) { _, _, _ -> error("unexpected native load") }
            }
        }
        copy(3)
        assertEquals("abc",target.readText())
        assertThrows(IllegalArgumentException::class.java) { copy(2) }
        assertEquals(0L,target.length())
    }
}
