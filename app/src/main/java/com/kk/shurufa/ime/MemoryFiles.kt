package com.kk.shurufa.ime

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Publish a complete snapshot from the same directory. File.renameTo can
 * silently fail when the destination already exists on desktop test hosts. */
internal fun File.replaceSnapshot(target: File) {
    try {
        Files.move(toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(toPath(), target.toPath(), REPLACE_EXISTING)
    }
}
