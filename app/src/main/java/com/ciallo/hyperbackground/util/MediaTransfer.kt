package com.ciallo.hyperbackground.util

import java.io.FileInputStream
import java.io.FileOutputStream

internal inline fun transferMedia(
    input: FileInputStream, output: FileOutputStream, limit: Long,
    copy: (FileInputStream, FileOutputStream, Long) -> Boolean,
) {
    val size = input.channel.size()
    require(size <= limit) { "Media file is too large" }
    if (size >= 2L * 1024 * 1024) {
        val complete = try { copy(input, output, size) } catch (_: java.io.IOException) { false }
        if (complete && output.channel.position() == size && input.channel.size() == size) return
        // A kernel/filesystem can refuse sendfile even after a short transfer.
        // Never append a full buffered replay to the partial data.
        input.channel.position(0)
        output.channel.truncate(0).position(0)
    }
    val buffer = ByteArray(64 * 1024)
    var written = 0L
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        written += n
        require(written <= limit) { "Media file is too large" }
        output.write(buffer, 0, n)
    }
}
