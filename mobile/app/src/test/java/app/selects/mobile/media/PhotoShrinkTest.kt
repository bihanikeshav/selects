package app.selects.mobile.media

import android.graphics.Bitmap
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import app.selects.mobile.db.Photo
import app.selects.mobile.video.Replacements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoShrinkTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun photo(id: Long, name: String, bytes: Long = 3_000_000) =
        Photo(id, "content://media/external/images/media/${100 + id}", name, "ready", null, null, null, "unreviewed", null, bytes = bytes, source = "gallery")

    @Test
    fun onlyPhotosWithSomethingToGain() {
        val all = listOf(photo(1, "a.jpg"), photo(2, "b.HEIC"), photo(3, "c.png"), photo(4, "d.jpg", 300_000), photo(5, "e.dng"))
        assertEquals(listOf(1L, 2L), PhotoShrink.worthwhile(all).map { it.id })
        assertEquals("a.heic", PhotoShrink.copyName("a.jpg"))
        assertEquals("b.x small.heic", PhotoShrink.copyName("b.x.HEIC"))
    }

    @Test
    fun theCopyKeepsDateAndPlace() {
        val file = File(context.cacheDir, "in.jpg")
        file.outputStream().use { Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        assertNull("nothing to find", PhotoCopies.exifOf(file.readBytes()))
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2025:03:10 11:00:00")
            setAttribute(ExifInterface.TAG_ORIENTATION, "6")
            setLatLong(30.33, 35.44)
            saveAttributes()
        }
        val block = PhotoCopies.exifBlock(context, Uri.fromFile(file))!!
        assertEquals("Exif", String(block, 0, 4))
        // Read as a JPEG holding nothing but the block.
        val length = block.size + 2
        val jpeg = byteArrayOf(-1, 0xD8.toByte(), -1, 0xE1.toByte(), (length shr 8).toByte(), length.toByte()) + block + byteArrayOf(-1, 0xD9.toByte())
        val back = ExifInterface(jpeg.inputStream())
        assertEquals("2025:03:10 11:00:00", back.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals(30.33, back.latLong!![0], 0.001)
        assertEquals("the pixels are upright", 1, back.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
    }

    @Test
    fun aBadCopyIsTold() {
        val grey = IntArray(100) { 0xFF808080.toInt() }
        assertEquals(0.0, PhotoShrink.difference(grey, grey), 0.0)
        assertTrue(PhotoShrink.difference(grey, IntArray(100) { 0xFF00FF00.toInt() }) > 100)
    }

    @Test
    fun copiesAreNotBroughtUpAgain() {
        val all = listOf(photo(1, "a.jpg"), photo(2, "a.heic"), photo(3, "c.jpg"))
        assertTrue(PhotoShrink.settled(context, all).isEmpty())
        PhotoShrink.copied(context, Uri.parse("content://media/external_primary/images/media/102"))
        assertEquals(setOf(2L), PhotoShrink.settled(context, all))
    }

    @Test
    fun aPhotoAndAVideoOfTheSameNumberAreBothRemembered() {
        val copy = Uri.parse("content://media/external/video/media/9")
        Replacements.record(context, 12, "video", copy, 10, Replacements.VIDEO)
        Replacements.record(context, 12, "photo", copy, 10, Replacements.PHOTO)
        val all = Replacements.all(context)
        assertEquals(setOf("video", "photo"), all.map { it.originalUri }.toSet())
        assertEquals(2, all.map { it.key }.toSet().size)
        Replacements.forget(context, all.filter { !it.isVideo })
        assertEquals("video", Replacements.all(context).single().originalUri)
        // A RAW noted by an older version, under its bare number.
        File(context.filesDir, "replacements.json").writeText("{\"7\":{\"uri\":\"raw\",\"copy\":\"c\",\"kind\":\"raw\"}}")
        Replacements.forget(context, Replacements.all(context))
        assertTrue(Replacements.all(context).isEmpty())
    }
}
