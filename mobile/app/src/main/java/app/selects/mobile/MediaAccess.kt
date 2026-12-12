package app.selects.mobile

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

object MediaAccess {
    fun includedSources(context: Context): Set<AlbumSource> =
        context
            .getSharedPreferences("gallery_filters", 0)
            .getStringSet("included_sources", emptySet())
            .orEmpty()
            .mapNotNull { runCatching { AlbumSource.valueOf(it) }.getOrNull() }
            .toSet()

    /** Whether [photo] is no longer in the gallery, or is in its trash. When Android does not say, it counts as gone. */
    fun isGone(context: Context, photo: Photo): Boolean {
        val uri = Uri.parse(photo.uri)
        return isTrashed(context, uri) || runCatching { context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { !it.moveToFirst() } }.getOrNull() != false
    }

    fun isTrashed(context: Context, uri: Uri): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        return try {
            val args =
                Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                }
            context.contentResolver
                .query(uri, arrayOf(MediaStore.Images.Media.IS_TRASHED), args, null)
                ?.use { it.moveToFirst() && it.getInt(0) == 1 } ?: false
        } catch (_: Exception) {
            false
        }
    }

    fun permissions(): Array<String> =
        when {
            Build.VERSION.SDK_INT >= 34 ->
                arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                )
            Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
            Build.VERSION.SDK_INT >= 29 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            // Android 9 asks for both in one question. Writing is only for new files: stories and smaller copies.
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

    /** Whether new files can go in the gallery. Only Android 9 needs a permission for that. */
    fun canSave(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 29 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun full(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
            else Manifest.permission.READ_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED

    fun any(context: Context): Boolean =
        full(context) ||
            (Build.VERSION.SDK_INT >= 34 &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                ) == PackageManager.PERMISSION_GRANTED)

    /** Videos readable (Clean up's Big videos). Asked for together with photos. */
    fun videos(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED

    /** Only the video permission, for an app that already has photos. */
    fun videoPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_VIDEO) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    fun location(context: Context): Boolean =
        Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    /** A MediaStore video, whose thumbnail Android makes the same way as a photo's. */
    fun video(uri: Uri): Boolean =
        uri.authority == MediaStore.AUTHORITY &&
            uri.pathSegments.let { it.size >= 4 && it[it.size - 3] == "video" && it[it.size - 2] == "media" && it.last().toLongOrNull() != null }

    fun direct(uri: Uri): Boolean =
        uri.authority == MediaStore.AUTHORITY &&
            uri.pathSegments.let {
                it.size >= 4 &&
                    it[it.size - 3] == "images" &&
                    it[it.size - 2] == "media" &&
                    it.last().toLongOrNull() != null
            }

    /** Every photo in the gallery, or those [where] selects. */
    fun images(context: Context, where: String? = null): List<MediaEntry> {
        val collection =
            if (Build.VERSION.SDK_INT >= 29)
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val columns =
            arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.BUCKET_ID,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            ) +
                if (Build.VERSION.SDK_INT >= 29) arrayOf(MediaStore.MediaColumns.RELATIVE_PATH)
                else arrayOf(MediaStore.MediaColumns.DATA)
        return context.contentResolver
            .query(collection, columns, where, null, "${MediaStore.Images.Media._ID} ASC")
            ?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val taken = c.getLong(2).takeIf { it > 0 } ?: 0
                        add(
                            MediaEntry(
                                ContentUris.withAppendedId(collection, c.getLong(0)).toString(),
                                c.getString(1) ?: "Photo",
                                taken,
                                c.getString(6) ?: "Gallery",
                                c.getString(5) ?: "",
                                c.getLong(4),
                                c.getLong(3),
                                relativePath =
                                    if (Build.VERSION.SDK_INT >= 29) c.getString(7).orEmpty()
                                    else GallerySave.folderOf(c.getString(7)),
                            )
                        )
                    }
                }
            } ?: throw java.io.IOException("Gallery provider unavailable")
    }

    fun selected(context: Context, uri: Uri): MediaEntry {
        if (direct(uri)) {
            val cols =
                arrayOf(
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.DATE_TAKEN,
                    MediaStore.Images.Media.DATE_MODIFIED,
                    MediaStore.Images.Media.SIZE,
                    MediaStore.Images.Media.BUCKET_ID,
                    MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                ) +
                    if (Build.VERSION.SDK_INT >= 29) arrayOf(MediaStore.MediaColumns.RELATIVE_PATH)
                    else arrayOf(MediaStore.MediaColumns.DATA)
            context.contentResolver.query(uri, cols, null, null, null)?.use { c ->
                if (c.moveToFirst())
                    return MediaEntry(
                        uri.toString(),
                        c.getString(0) ?: "Photo",
                        c.getLong(1).takeIf { it > 0 } ?: 0,
                        c.getString(5) ?: "Gallery",
                        c.getString(4) ?: "",
                        c.getLong(3),
                        c.getLong(2),
                        relativePath =
                            if (Build.VERSION.SDK_INT >= 29) c.getString(6).orEmpty() else GallerySave.folderOf(c.getString(6)),
                    )
            }
        }
        return context.contentResolver
            .query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )
            ?.use {
                if (it.moveToFirst())
                    MediaEntry(
                        uri.toString(),
                        it.getString(0) ?: "Photo",
                        bytes = it.getLong(1),
                        album = "Selected photos",
                    )
                else null
            } ?: MediaEntry(uri.toString(), "Photo", album = "Selected photos")
    }

    /**
     * Metadata versions: 1 dates, 2 dates and location (both before SEF); 3 dates and the
     * Samsung SEF trailer, 4 dates, location and SEF. A row below the scan's version is read
     * again, but only for what it lacks: rows at 1 or 2 get just the SEF tail read.
     */
    fun metadataVersion(locationAllowed: Boolean): Int = if (locationAllowed) 4 else 3

    internal fun hasLocation(version: Int): Boolean = version == 2 || version >= 4

    internal fun hasSef(version: Int): Boolean = version >= 3

    /** The SEF trailer of a camera JPEG/HEIC, or null (not a candidate, or no trailer). */
    private fun sef(context: Context, entry: MediaEntry, original: Uri): Sef? =
        if (SamsungSef.candidate(entry.name, entry.relativePath, entry.album))
            SamsungSef.read(context, original)
        else null

    private fun MediaEntry.withSef(sef: Sef?): MediaEntry =
        copy(burstId = sef?.burstId, burstBest = sef?.burstBest == true)

    fun metadata(
        context: Context,
        entry: MediaEntry,
        old: Photo?,
        locationAllowed: Boolean = location(context),
        readOriginal: Boolean = true,
    ): MediaEntry {
        val version = metadataVersion(locationAllowed)
        val fresh = old != null && old.bytes == entry.bytes && old.modified == entry.modified
        fun cached(o: Photo) =
            entry.copy(
                taken = entry.taken.takeIf { it > 0 } ?: o.taken,
                latitude = o.latitude,
                longitude = o.longitude,
                burstId = o.burstId,
                burstBest = o.burstBest,
                metadataRead = true,
            )
        if (fresh && old!!.metadataVersion >= version) return cached(old)
        val candidate = SamsungSef.candidate(entry.name, entry.relativePath, entry.album)
        val uri = Uri.parse(entry.uri)
        val original =
            if (Build.VERSION.SDK_INT >= 29 && locationAllowed && direct(uri))
                MediaStore.setRequireOriginal(uri)
            else uri
        // Dates and location are current; only the SEF trailer is missing (backfill): one small
        // read at the end of the file, no EXIF parse.
        if (
            fresh &&
                (!locationAllowed || hasLocation(old!!.metadataVersion)) &&
                !hasSef(old!!.metadataVersion)
        ) {
            if (!candidate) return cached(old).copy(burstId = null, burstBest = false)
            if (!readOriginal) return entry.copy(taken = entry.taken.takeIf { it > 0 } ?: old.taken)
            return cached(old).withSef(sef(context, entry, original))
        }
        if (!locationAllowed && entry.taken > 0) {
            if (!candidate) return entry.copy(metadataRead = true)
            if (readOriginal) return entry.withSef(sef(context, entry, original)).copy(metadataRead = true)
        }
        if (!readOriginal)
            return entry.copy(
                taken =
                    entry.taken.takeIf { it > 0 }
                        ?: old?.taken?.takeIf { it > 0 }
                        ?: entry.modified * 1000
            )
        return try {
            fun read(exif: ExifInterface): MediaEntry {
                val gps = if (locationAllowed) exif.latLong else null
                return entry.copy(
                    taken =
                        entry.taken.takeIf { it > 0 }
                            ?: exifTime(
                                exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                                exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
                            )
                            ?: entry.modified * 1000,
                    latitude = gps?.get(0),
                    longitude = gps?.get(1),
                    metadataRead = true,
                )
            }
            val result =
                context.contentResolver.openInputStream(original)?.use { read(ExifInterface(it)) }
            result?.withSef(sef(context, entry, original))
                ?: entry.copy(taken = entry.taken.takeIf { it > 0 } ?: entry.modified * 1000)
        } catch (_: Exception) {
            entry.copy(taken = entry.taken.takeIf { it > 0 } ?: entry.modified * 1000)
        }
    }

    internal fun exifTime(
        date: String?,
        offset: String?,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long? =
        try {
            if (date == null) null
            else
                LocalDateTime.parse(
                        date,
                        DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss")
                            .withResolverStyle(ResolverStyle.STRICT),
                    )
                    .atZone(offset?.let { ZoneOffset.of(it) } ?: zone)
                    .toInstant()
                    .toEpochMilli()
        } catch (_: Exception) {
            null
        }
}

/** Prefer the installed Samsung gallery. Other phones choose their native content provider. */
class NativeGalleryContract : ActivityResultContract<Unit, List<Uri>>() {
    override fun createIntent(context: Context, input: Unit): Intent {
        val intent =
            Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
        val samsung = Intent(intent).setPackage("com.sec.android.gallery3d")
        return if (samsung.resolveActivity(context.packageManager) != null) samsung
        else Intent.createChooser(intent, "Choose a gallery")
    }

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> {
        if (resultCode != Activity.RESULT_OK || intent == null) return emptyList()
        return buildList {
                intent.data?.let { add(it) }
                intent.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) add(clip.getItemAt(i).uri)
                }
            }
            .distinct()
    }
}
