package app.selects.mobile

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.selects.mobile.ml.Engines
import app.selects.mobile.ui.Images
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What differs between Android versions, on a real one: reading the gallery, saving to it, the chip
 * check and the app itself. Run by scripts/old_android_check.sh on an emulator, never on a phone in
 * use: it adds photos to the gallery.
 */
@RunWith(AndroidJUnit4::class)
class OldAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Before
    fun allow() {
        // Photo places need their own permission from Android 10 on.
        val place = if (Build.VERSION.SDK_INT >= 29) arrayOf(android.Manifest.permission.ACCESS_MEDIA_LOCATION) else emptyArray()
        (MediaAccess.permissions() + place).forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }
    }

    private fun eventually(what: String, seconds: Int = 60, done: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!done()) {
            assertTrue("Timed out: $what", System.currentTimeMillis() < end)
            Thread.sleep(500)
        }
    }

    private fun insert(collection: Uri, name: String, type: String, folder: String, taken: Long, bytes: ByteArray): Uri {
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, type)
                put("datetaken", taken)
                GallerySave.place(this, folder)
            }
        val uri = context.contentResolver.insert(collection, values)!!
        context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
        GallerySave.finish(context, uri)
        return uri
    }

    private fun photo(index: Int): Uri {
        val bitmap = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
        for (y in 0 until 900 step 30) for (x in 0 until 1200 step 30)
            for (dy in 0 until 30) for (dx in 0 until 30) bitmap.setPixel(x + dx, y + dy, Color.rgb((x / 5 + index * 40) % 256, (y / 4) % 256, (x + y) / 9 % 256))
        val file = File(context.cacheDir, "in.jpg").apply { outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2025:03:%02d 1%d:00:00".format(10 + index / 3, index % 9))
            setLatLong(30.33, 35.44)
            saveAttributes()
        }
        return insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "trip-${System.nanoTime()}.jpg", "image/jpeg", "DCIM/Camera/", 1_741_600_000_000 + index * 3_600_000L, file.readBytes())
    }

    @Test
    fun readsTheGallery() = runBlocking<Unit> {
        val uri = photo(0)
        assertTrue(MediaAccess.full(context) && MediaAccess.canSave(context))
        eventually("the photo in the gallery") { MediaAccess.images(context).any { it.uri.toUri().lastPathSegment == uri.lastPathSegment && it.bytes > 0 } }
        val entry = MediaAccess.images(context).first { it.uri.toUri().lastPathSegment == uri.lastPathSegment }
        assertEquals("DCIM/Camera/", entry.relativePath)
        val full = Images.full(context, shown(entry), 800)
        assertNotNull(full)
        assertNotNull(Images.thumbnail(context, shown(entry), 384))
    }

    private fun shown(e: MediaEntry) =
        Photo(id = 1, uri = e.uri, name = e.name, status = "ready", preview = null, score = null, reason = null, decision = "unreviewed", error = null, taken = e.taken, source = "gallery")

    @Test
    fun savesAStoryToTheGallery() {
        val frame = Bitmap.createBitmap(400, 500, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val first = InstaFrames.save(context, "Old Android", listOf(frame, frame))
        val again = InstaFrames.save(context, "Old Android", listOf(frame))
        assertEquals(2, first.size)
        assertEquals(1, again.size)
        for (uri in first + again) {
            val entry = MediaAccess.selected(context, uri)
            assertEquals("Pictures/Selects/Instagram/Old Android/", entry.relativePath)
            assertTrue(entry.bytes > 0)
            context.contentResolver.openInputStream(uri)!!.use { assertTrue(it.read() >= 0) }
        }
    }

    @Test
    fun keepsPartOfAVideo() {
        val bytes = instrumentation.context.assets.open("small.mp4").use { it.readBytes() }
        val uri = insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "clip-${System.nanoTime()}.mp4", "video/mp4", "DCIM/Camera/", 1_741_600_000_000, bytes)
        val id = uri.lastPathSegment!!.toLong()
        eventually("the video in the gallery") { Videos.list(context).any { it.id == id && it.durationMs > 0 && it.width > 0 } }
        val video = Videos.list(context).first { it.id == id }
        assertEquals("DCIM/Camera/", video.relativePath)
        VideoShrinkWorker.trim(context, id, 0, video.durationMs / 2)
        eventually("the cut in the gallery", 120) { Videos.list(context).any { it.name == video.name.substringBeforeLast('.') + " cut.mp4" && it.bytes > 0 } }
        assertTrue(Videos.list(context).any { it.id == id })
    }

    @Test
    fun checksTheChip() {
        Engines.qualcomm()
        assertTrue(Engines.chip().isNotBlank())
        assertTrue(Updates.installed(context).first > 0)
        // Asking is all an emulator can do: it must answer rather than fail.
        Updates.needsPermission(context)
    }

    @Test
    fun opensAndSortsTrips() {
        repeat(24) { photo(it) }
        ActivityScenario.launch(MainActivity::class.java).use { app ->
            eventually("photos read into the app", 180) { PhotoStore(context).use { s -> s.catalog().count { it.latitude != null && it.relativePath == "DCIM/Camera/" } } >= 20 }
            Thread.sleep(8_000)
            assertEquals(Lifecycle.State.RESUMED, app.state)
            val shot = instrumentation.uiAutomation.takeScreenshot()
            assertNotNull(shot)
            File(context.getExternalFilesDir(null), "home.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
