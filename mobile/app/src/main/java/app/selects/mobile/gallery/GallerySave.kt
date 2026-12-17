package app.selects.mobile.gallery

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore.MediaColumns
import java.io.File

/**
 * Puts a new file in a folder of the phone's gallery. Android 10 takes the folder and keeps the file
 * hidden until it is written; Android 9 only knows full paths, and reads the file when told to.
 */
object GallerySave {
    /** Where the file goes: [folder] like "Pictures/Selects/". DISPLAY_NAME must be set already. */
    fun place(values: ContentValues, folder: String) {
        if (Build.VERSION.SDK_INT >= 29) {
            values.put(MediaColumns.RELATIVE_PATH, folder)
            values.put(MediaColumns.IS_PENDING, 1)
        } else {
            @Suppress("DEPRECATION") val dir = File(Environment.getExternalStorageDirectory(), folder).apply { mkdirs() }
            values.put(MediaColumns.DATA, free(dir, values.getAsString(MediaColumns.DISPLAY_NAME)).path)
        }
    }

    /** Once the bytes are in: shows the file to every gallery app. A copy gets its original's [dates]. */
    fun finish(context: Context, uri: Uri, dates: GalleryDates.Dates? = null) {
        val resolver = context.contentResolver
        if (dates != null) GalleryDates.setModified(context, uri, dates.modified)
        if (Build.VERSION.SDK_INT >= 29) 
            resolver.update(
                uri,
                ContentValues().apply {
                    // Only now does Android take this one.
                    if (dates != null && dates.added > 0) put(MediaColumns.DATE_ADDED, dates.added)
                    put(MediaColumns.IS_PENDING, 0)
                },
                null,
                null,
            )
        else {
            val file = resolver.query(uri, arrayOf(MediaColumns.DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }?.let(::File) ?: return
            resolver.update(uri, ContentValues().apply { put(MediaColumns.SIZE, file.length()) }, null, null)
            MediaScannerConnection.scanFile(context, arrayOf(file.path), null, null)
        }
    }

    /** [name], or "name (1)" and so on when a file is there already: nothing is ever written over. */
    internal fun free(dir: File, name: String): File {
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        return generateSequence(0) { it + 1 }.map { File(dir, if (it == 0) name else "${name.substring(0, dot)} ($it)${name.substring(dot)}") }.first { !it.exists() }
    }

    /** The folder of a full path, as Android 10's RELATIVE_PATH writes it: "DCIM/Camera/". */
    fun folderOf(path: String?): String {
        @Suppress("DEPRECATION") val root = Environment.getExternalStorageDirectory().path + "/"
        val inside =
            when {
                path == null -> return ""
                path.startsWith(root) -> path.removePrefix(root)
                // A memory card: /storage/1234-5678/DCIM/Camera/a.jpg
                path.startsWith("/storage/") -> path.removePrefix("/storage/").substringAfter('/', "")
                else -> return ""
            }
        return if ('/' in inside) inside.substringBeforeLast('/') + "/" else ""
    }
}
