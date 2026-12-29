package app.aaps.ui.compose.stats

import android.util.AtomicFile
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * Same private files as before. Readers and writers are serialized by the owning store.
 * A failed replacement must throw and leave the previous version intact. File.renameTo()
 * can silently fail on an existing destination, including under Robolectric on Windows.
 */
internal fun AtomicFile.replaceReview(write: (FileOutputStream) -> Unit) {
    val target = baseFile.toPath()
    Files.createDirectories(requireNotNull(target.parent))
    val temp = target.resolveSibling(target.fileName.toString() + ".pending")
    try {
        FileOutputStream(temp.toFile()).use { stream ->
            write(stream)
            stream.flush()
            stream.fd.sync()
        }
        Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temp)
    }
}

internal fun AtomicFile.clearPendingReview() {
    val target = baseFile.toPath()
    Files.deleteIfExists(target.resolveSibling(target.fileName.toString() + ".pending"))
}
