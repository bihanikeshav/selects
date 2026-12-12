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

    /** Petra, however the numbers are padded. */
    private fun assertPlace(text: String?) {
        val (lat, lon) = Regex("[+-][0-9.]+").findAll(text.orEmpty()).map { it.value.toDouble() }.toList().also { assertTrue("place: $text", it.size >= 2) }
        assertEquals(30.3285, lat, 0.001)
        assertEquals(35.4444, lon, 0.001)
    }

    /** The smaller copy stands where the original stood: same folder, same moment, same place. */
    @Test
    fun aSmallerCopyKeepsTheDateAndPlace() {
        val bytes = instrumentation.context.assets.open("dated.mp4").use { it.readBytes() }
        val taken = 1_741_770_930_000 // As in the file: 12 March 2025, 09:15:30.
        // Put there by someone else, like the camera's: Android hides the place of such a file.
        val file0 = "dated-${System.nanoTime()}.mp4"
        val here = File(context.getExternalFilesDir(null), file0).apply { writeBytes(bytes) }
        fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }
        shell("mkdir -p /sdcard/DCIM/Camera")
        shell("cp ${here.path} /sdcard/DCIM/Camera/$file0")
        android.media.MediaScannerConnection.scanFile(context, arrayOf("/storage/emulated/0/DCIM/Camera/$file0"), null, null)
        eventually("the video in the gallery") { Videos.list(context).any { it.name == file0 && it.durationMs > 0 && it.width > 0 } }
        val original = Videos.list(context).first { it.name == file0 }
        val id = original.id
        assertEquals(taken, original.taken)
        // What the encoder does by itself, for the record.
        val raw = File(context.cacheDir, "raw.mp4")
        runBlocking { assertTrue(VideoShrinkWorker.export(context, original, raw, null, ShrinkTo.P480, ShrinkTo.P480.bitrate)) }
        android.util.Log.i("VIDEOPLACE", "Android ${Build.VERSION.SDK_INT}, encoder alone: ${VideoPlace.read(context, "file://$raw")}, original: ${VideoPlace.read(context, original.uri)}")
        VideoShrinkWorker.shrink(context, listOf(id), ShrinkTo.P480)
        val name = Videos.copyName(original.name, ShrinkTo.P480)
        eventually("the copy in the gallery", 180) { Videos.list(context).any { it.name == name && it.bytes > 0 && it.width > 0 } }
        val copy = Videos.list(context).first { it.name == name }
        assertEquals("DCIM/Camera/", copy.relativePath)
        assertEquals("the moment in the gallery", taken, copy.taken)
        assertPlace(VideoPlace.read(context, original.uri))
        val file = File(context.cacheDir, "copy.mp4")
        val whole = if (Build.VERSION.SDK_INT >= 29) MediaStore.setRequireOriginal(copy.uri.toUri()) else copy.uri.toUri()
        context.contentResolver.openInputStream(whole)!!.use { i -> file.outputStream().use { i.copyTo(it) } }
        val info = android.media.MediaMetadataRetriever().apply { setDataSource(file.path) }
        assertEquals("20250312T091530.000Z", info.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DATE))
        assertPlace(info.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_LOCATION))
        info.release()
    }

    /** Copies made before places were carried get theirs while the original is still here. */
    @Test
    fun anOlderCopyGetsItsPlaceBack() {
        fun add(asset: String) =
            insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "older-${System.nanoTime()}.mp4", "video/mp4", "DCIM/Camera/", 1_741_770_930_000, instrumentation.context.assets.open(asset).use { it.readBytes() })
        val original = add("dated.mp4")
        val copy = add("wide.mp4")
        assertEquals(null, VideoPlace.read(context, copy.toString()))
        Replacements.record(context, original.lastPathSegment!!.toLong(), original.toString(), copy, 0, Replacements.VIDEO)
        VideoPlace.repair(context)
        assertPlace(VideoPlace.read(context, copy.toString()))
        assertTrue(VideoCheck.info(context, copy.toString())!!.durationUs > 0)
    }

    /** A photo, a clip and another photo in one video, with coloured bars around the wide clip. */
    @Test
    fun makesAReel() = runBlocking<Unit> {
        val bytes = instrumentation.context.assets.open("wide.mp4").use { it.readBytes() }
        val uri = insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "reel-${System.nanoTime()}.mp4", "video/mp4", "DCIM/Camera/", 1_741_600_000_000, bytes)
        val id = uri.lastPathSegment!!.toLong()
        eventually("the video in the gallery") { Videos.list(context).any { it.id == id && it.durationMs > 0 && it.width > 0 } }
        val video = Videos.list(context).first { it.id == id }
        val shots = (0..1).map { i -> Slide.Shot(shown(MediaEntry(photo(i).toString(), "r$i", 1_741_600_000_000, "Camera", "", 1, 0)), "", i) }
        val clip = Slide.Clip(video, 0, video.durationMs)
        val slides = listOf(shots[0], clip, shots[1])
        val timing = listOf(1_000L, clip.lengthMs, 1_000L)
        val file = File(context.cacheDir, "reel.mp4")
        val made = Reels.render(context, slides, timing, InstaFormat.REEL, FrameFill.COLOUR, file, { InstaFrame(fit = false) })
        assertTrue("render", made)
        val info = VideoCheck.info(file)!!
        assertEquals(1080L * 1920, info.width.toLong() * info.height)
        assertTrue("sound", info.hasAudio)
        assertEquals(timing.sum() / 1000.0, info.durationUs / 1_000_000.0, 0.4)
        val saved = Reels.save(context, file, "Old Android", "Old Android reel")
        assertNotNull(saved)
        // A frame from each part, to look at.
        val retriever = android.media.MediaMetadataRetriever()
        retriever.setDataSource(file.path)
        listOf(500L, 1_000 + clip.lengthMs / 2, 1_500 + clip.lengthMs).forEachIndexed { i, ms ->
            // A busy emulator's decoder can time out; a broken video fails every time.
            val frame =
                (0 until 4).firstNotNullOfOrNull { tries ->
                    Thread.sleep(tries * 3_000L)
                    retriever.getFrameAtTime(ms * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST)
                }
            assertNotNull("frame $i", frame)
            // The wide clip sits whole in the middle: one colour above it, many in it.
            if (i == 1) {
                fun colours(y: Int) = (20 until 1060 step 20).map { x -> frame!!.getPixel(x, y).let { c -> Triple(Color.red(c) / 32, Color.green(c) / 32, Color.blue(c) / 32) } }.toSet().size
                assertTrue("bars", colours(200) <= 2)
                assertTrue("the clip itself", colours(960) >= 4)
            }
            File(context.getExternalFilesDir(null), "reel-$i.png").outputStream().use { frame!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        retriever.release()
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
