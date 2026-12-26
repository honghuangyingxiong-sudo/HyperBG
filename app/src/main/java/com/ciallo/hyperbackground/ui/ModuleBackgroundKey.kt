package com.ciallo.hyperbackground.ui

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

// Main thread only. A random download is for the next page, not the current frame.
internal class PageImageRefresh {
    var fetching = false
    private var ready = false

    fun finished(error: String?) {
        fetching = false
        ready = error == null
    }

    fun consumeReady(): Boolean = ready.also { ready = false }
}

internal data class ModuleBackgroundKey(
    val file: File,
    val identity: Any,
    val modified: FileTime,
    val bytes: Long,
)

// ConfigManager replaces files by rename. File identity distinguishes two replacements
// even when the path, size and timestamp coincide. Never hash or reread the image here.
internal fun moduleBackgroundKey(file: File): ModuleBackgroundKey? {
    if (!file.isFile) return null
    return try {
        val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        ModuleBackgroundKey(file, attrs.fileKey() ?: attrs.creationTime(), attrs.lastModifiedTime(), attrs.size())
    } catch (_: IOException) {
        null // The selected file may have been removed during a refresh.
    }
}
