package app.selects.mobile.util

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Writes [text] beside [file] and swaps it in, so a stop half way leaves the old file, never half a new one. Throws when it cannot. */
fun writeWhole(file: File, text: String) {
    val tmp = File(file.path + ".tmp")
    tmp.outputStream().use {
        it.write(text.toByteArray())
        it.fd.sync()
    }
    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}

/** Writes [text] beside [file] and renames it over [file]; for caches, so a failed rename is let go. */
fun writeSwapped(file: File, text: String) {
    val tmp = File(file.path + ".tmp")
    tmp.writeText(text)
    tmp.renameTo(file)
}
