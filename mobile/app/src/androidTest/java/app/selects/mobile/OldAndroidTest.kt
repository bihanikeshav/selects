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
import app.selects.mobile.db.MediaEntry
import app.selects.mobile.db.Photo
import app.selects.mobile.db.PhotoStore
import app.selects.mobile.gallery.GalleryDates
import app.selects.mobile.gallery.GallerySave
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.media.PhotoShrink
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.Verdict
import app.selects.mobile.cleanup.Cleared
import app.selects.mobile.cleanup.ClearedLog
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.SmartGroup
import app.selects.mobile.story.Flipbook
import app.selects.mobile.story.FrameFill
import app.selects.mobile.story.InstaFormat
import app.selects.mobile.story.InstaFrame
import app.selects.mobile.story.InstaFrames
import app.selects.mobile.story.Reels
import app.selects.mobile.story.Slide
import app.selects.mobile.video.Replacements
import app.selects.mobile.video.ShrinkTo
import app.selects.mobile.video.VideoCheck
import app.selects.mobile.video.VideoPlace
import app.selects.mobile.video.Videos
import app.selects.mobile.google.GoogleBatchModel
import app.selects.mobile.google.GoogleBatches
import app.selects.mobile.update.Updates
import app.selects.mobile.library.Album
import app.selects.mobile.library.UiState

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

    /** Copies go where their originals were in apps that order by the day a file was added. */
    @Test
    fun copiesKeepTheDatesOfTheirOriginals() {
        val resolver = context.contentResolver
        val first = photo(1)
        val bytes = resolver.openInputStream(first)!!.use { it.readBytes() }
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "dated-${System.nanoTime()}.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put("datetaken", 1_741_600_000_000)
                GallerySave.place(this, "DCIM/Camera/")
            }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
        resolver.openOutputStream(uri)!!.use { it.write(bytes) }
        GallerySave.finish(context, uri, GalleryDates.Dates(1_741_700_000, 1_741_600_000))
        val saved = GalleryDates.of(context, uri)!!
        android.util.Log.i("SelectsDates", "saved on ${Build.VERSION.SDK_INT}: $saved")
        if (Build.VERSION.SDK_INT >= 29) assertEquals(1_741_700_000, saved.added)
        if (Build.VERSION.SDK_INT >= 30) assertEquals(1_741_600_000, saved.modified)

        // One made before, which still says it is new.
        if (Build.VERSION.SDK_INT < 30) return
        val name = MediaAccess.selected(context, first).name
        // The photo says when it was taken; Android may not.
        val taken = mapOf(first.lastPathSegment!!.toLong() to 1_741_600_000_000)
        val late = GalleryDates.late(context, taken).first { it.uri.toUri().lastPathSegment == first.lastPathSegment }
        assertTrue(GalleryDates.fix(context, late))
        assertEquals(GalleryDates.Dates(late.taken, late.taken), GalleryDates.of(context, first))
        assertEquals(name, MediaAccess.selected(context, first).name)
        assertTrue("the picture is the same", bytes.contentEquals(resolver.openInputStream(first)!!.use { it.readBytes() }))
        assertTrue(GalleryDates.late(context, taken).none { it.uri == late.uri })
        // Stopped half way: the next start shows it again.
        context.getSharedPreferences("gallery_dates", 0).edit().putStringSet("open", setOf("${late.uri}|${late.taken}")).commit()
        assertEquals(1, resolver.update(first, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 1) }, null, null))
        GalleryDates.recover(context)
        assertEquals(name, MediaAccess.selected(context, first).name)
        assertTrue(context.getSharedPreferences("gallery_dates", 0).getStringSet("open", null).isNullOrEmpty())
        assertTrue(MediaAccess.images(context).any { it.uri.toUri().lastPathSegment == first.lastPathSegment })
    }

    /** Restored from the trash, an original is listed beside its smaller copy again. */
    @Test
    fun aRestoredOriginalIsListedWithItsCopy() {
        if (Build.VERSION.SDK_INT < 30) return
        val resolver = context.contentResolver
        val original = photo(2)
        val copy = photo(3)
        val size = MediaAccess.selected(context, original).bytes
        Replacements.record(context, 1, original.toString(), copy, 1, Replacements.PHOTO, originalBytes = size, copyBytes = 1)
        val done = Replacements.all(context).filter { it.copy == copy.toString() }
        fun trash(on: Int) = assertEquals(1, resolver.update(original, ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, on) }, null, null))
        fun listed(): Boolean {
            Replacements.bringBack(context, { Replacements.present(context, it) }, { 1 })
            return Replacements.all(context).any { it.copy == copy.toString() }
        }
        trash(1)
        Replacements.setAside(context, done)
        assertTrue("in the trash", !listed())
        trash(0)
        assertTrue("restored", listed())
        Replacements.forget(context, done)
    }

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
        val taken = 1_741_770_930_000 // As in the file: 12 March 2025, 09:15:30.
        // Put there by someone else, like the camera's: Android hides the place of such a file.
        val file0 = "dated-${System.nanoTime()}.mp4"
        fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }
        shell("mkdir -p /sdcard/DCIM/Camera")
        // scripts/old_android_check.sh puts it there: the shell may not read the app's own folder.
        shell("cp /data/local/tmp/dated.mp4 /sdcard/DCIM/Camera/$file0")
        assertTrue("copied", file0 in shell("ls /sdcard/DCIM/Camera"))
        android.media.MediaScannerConnection.scanFile(context, arrayOf("/storage/emulated/0/DCIM/Camera/$file0"), null, null)
        eventually("the video in the gallery") { Videos.list(context).any { it.name == file0 && it.durationMs > 0 && it.width > 0 } }
        val original = Videos.list(context).first { it.name == file0 }
        val id = original.id
        assertEquals(taken, original.taken)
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

    /** Photos with a red "face" in a different place and size each: in the video it stays in one spot. */
    @Test
    fun makesAFlipbook() = runBlocking<Unit> {
        val pages =
            (0 until 10).map { i ->
                val bitmap = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
                val side = 120f + 12 * i
                val (x, y) = 100f + 80 * i to 60f + 50 * i
                android.graphics.Canvas(bitmap).apply {
                    drawColor(Color.rgb(20, 60 + 15 * i, 200 - 15 * i))
                    drawRect(x, y, x + side, y + side, android.graphics.Paint().apply { color = Color.RED })
                }
                val bytes = java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
                val taken = 1_600_000_000_000 + i * 40 * 86_400_000L
                val uri = insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "flip-${System.nanoTime()}.jpg", "image/jpeg", "DCIM/Camera/", taken, bytes)
                val photo = shown(MediaEntry(uri.toString(), "f$i", taken, "Camera", "", 1, 0)).copy(id = i + 1L)
                photo to app.selects.mobile.faces.Face(i + 1L, i + 1L, x / 1200, y / 900, side / 1200, side / 900, 0.9f, 150, 0f, 0f, null, 7)
            }.let { made -> Flipbook.book(made.map { it.first }, made.associate { (p, f) -> p.id to listOf(f) }, 7).pages() }
        assertEquals(10, pages.size)
        val saved = Flipbook.make(context, pages, Flipbook.SPEED, "Old Android flipbook") {}
        assertNotNull("made and saved", saved)
        val info = VideoCheck.info(context, saved.toString())!!
        assertEquals(1080L * 1920, info.width.toLong() * info.height)
        assertEquals(Flipbook.lengthMs(10, Flipbook.SPEED) / 1000.0, info.durationUs / 1_000_000.0, 0.3)
        val retriever = android.media.MediaMetadataRetriever()
        retriever.setDataSource(context, saved)
        listOf(0, 4, 9).forEach { i ->
            val frame =
                (0 until 4).firstNotNullOfOrNull { tries ->
                    Thread.sleep(tries * 3_000L)
                    retriever.getFrameAtTime((i * Flipbook.pageMs(Flipbook.SPEED) + 100) * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST)
                }
            assertNotNull("frame $i", frame)
            File(context.getExternalFilesDir(null), "reel-flip$i.png").outputStream().use { frame!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
            fun red(x: Int, y: Int) = frame!!.getPixel(x, y).let { Color.red(it) > 150 && Color.green(it) < 110 && Color.blue(it) < 110 }
            assertTrue("the face's middle in $i", red(540, 768))
            // It is 499 tall in every page: red just inside, not just outside.
            assertTrue("same size in $i", red(540, 768 - 215) && red(540, 768 + 215) && !red(540, 768 - 290) && !red(540, 768 + 290))
        }
        retriever.release()
        // The most pages at the highest speed, and a few at the lowest.
        for ((count, speed) in listOf(Flipbook.LIMIT to Flipbook.SPEEDS.last(), 3 to Flipbook.SPEEDS.first())) {
            val many = List(count) { pages[it % pages.size] }
            val other = Flipbook.make(context, many, speed, "Old Android flipbook") {}
            assertNotNull("$count photos, $speed a second", other)
            assertEquals("$count photos, $speed a second", Flipbook.lengthMs(count, speed) / 1000.0, VideoCheck.info(context, other.toString())!!.durationUs / 1_000_000.0, 0.8)
        }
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

    private fun shellOut(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }

    /** Presses the positive button of Android's own question. */
    private fun allowAsked() {
        eventually("Android's question", 40) {
            fun press(n: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
                n ?: return false
                if (n.isClickable && n.text?.toString()?.equals("allow", ignoreCase = true) == true) return n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                return (0 until n.childCount).any { press(n.getChild(it)) }
            }
            press(instrumentation.uiAutomation.rootInActiveWindow)
        }
    }

    /**
     * A batch from Google Photos, finished for real: files another app put in Restored are moved or
     * removed through Android's questions. Only the batch's own files change, and what is kept
     * keeps its place and date.
     */
    @Test
    fun finishingAGoogleBatchTouchesOnlyItsOwnFiles() = runBlocking<Unit> {
        org.junit.Assume.assumeTrue(Build.VERSION.SDK_INT >= 30)
        val tag = "g${System.nanoTime()}"
        // Petra's photo, put in the folders by the shell, as Google Photos and the camera would.
        val source = photo(1)
        val sourceName = MediaAccess.images(context).first { it.uri.toUri().lastPathSegment == source.lastPathSegment }.name
        shellOut("mkdir -p /sdcard/DCIM/Restored")
        fun put(name: String, folder: String) = shellOut("cp /sdcard/DCIM/Camera/$sourceName /sdcard/DCIM/$folder/$tag-$name.jpg")
        fun scan(vararg files: String) = android.media.MediaScannerConnection.scanFile(context, files.map { "/storage/emulated/0/DCIM/$it.jpg" }.toTypedArray(), null, null)
        fun folders() = MediaAccess.images(context).filter { it.name.startsWith(tag) }.associate { it.name.removePrefix("$tag-").removeSuffix(".jpg") to it.relativePath }
        GoogleBatches.write(context, GoogleBatches.Saved())
        GoogleBatches.ledger(context).delete()
        context.getSharedPreferences("google", 0).edit().clear().commit()
        put("old", "Restored")
        put("mine", "Camera")
        fun film(name: String) = shellOut("cp /data/local/tmp/dated.mp4 /sdcard/DCIM/Restored/$tag-$name.mp4")
        fun films() = Videos.list(context).filter { it.name.startsWith(tag) && it.bytes > 0 }.map { it.name.removePrefix("$tag-") }.toSet()
        fun scanFilm(name: String) = android.media.MediaScannerConnection.scanFile(context, arrayOf("/storage/emulated/0/DCIM/Restored/$tag-$name.mp4"), null, null)
        film("old")
        scanFilm("old")
        scan("Restored/$tag-old", "Camera/$tag-mine")
        eventually("the first files") { folders().size == 2 && films().size == 1 }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val model = GoogleBatchModel(context.applicationContext as android.app.Application)
            model.start("March 2025", java.time.YearMonth.of(2025, 3), include = false) {}
            eventually("the batch") { GoogleBatches.read(context).batch != null }
            for (n in listOf("keep", "drop1", "drop2")) put(n, "Restored")
            film("new")
            scanFilm("new")
            scan("Restored/$tag-keep", "Restored/$tag-drop1", "Restored/$tag-drop2")
            eventually("the batch's files") { folders().size == 5 && films().size == 2 }

            val photos =
                MediaAccess.images(context).filter { GoogleBatches.restored(it.relativePath) }.mapIndexed { i, e ->
                    Photo(id = 500L + i, uri = e.uri, name = e.name, status = "ready", preview = null, score = null, reason = null, decision = "unreviewed", error = null, taken = e.taken, source = "gallery", relativePath = e.relativePath, bytes = e.bytes, modified = e.modified)
                }
            // As if they were in one album, and only "keep" was good.
            val library = UiState(albums = listOf(Album(SmartGroup("month:x", GroupKind.MONTH, photos, "", ""), "", "", "", emptyList(), 2025, false)))
            suspend fun sort() = model.sort(library) { list -> list.map { Verdict(it, if (it.name == "$tag-keep.jpg") Pile.BEST else Pile.REJECTED, "") } }
            model.dontWait()
            sort()
            assertEquals(listOf("$tag-keep.jpg"), model.state.value.plan!!.keep.map { it.name })
            assertEquals(3, model.state.value.plan!!.remove.size)

            suspend fun finish() {
                // The app is in front again before Android is asked, as when the owner taps Finish.
                var ask = model.finish()
                while (ask != null) {
                    val sender = ask.intentSender
                    // For a result, as the app does: Android only asks for an app it can name.
                    scenario.onActivity { it.startIntentSenderForResult(sender, 77, null, 0, 0, 0) }
                    allowAsked()
                    Thread.sleep(3_000)
                    ask = model.answered(true)
                }
            }
            finish()
            eventually("the rest") { folders().size == 3 && films().size == 1 }
            assertEquals("the video that was there before", setOf("old.mp4"), films())
            assertEquals(mapOf("old" to "DCIM/Restored/", "mine" to "DCIM/Camera/", "keep" to "DCIM/Selects/"), folders())
            assertEquals(null, GoogleBatches.read(context).batch)
            val marks = GoogleBatches.marks(context)
            assertTrue("$marks", marks["picked"] == 1 && marks["weak"] == 2 && marks["fine"] == 1)
        }
        // Moved, not copied: place and date are in the file as before.
        val keptUri = MediaAccess.images(context).first { it.name == "$tag-keep.jpg" }.uri.toUri()
        context.contentResolver.openInputStream(MediaStore.setRequireOriginal(keptUri))!!.use {
            val exif = ExifInterface(it)
            assertEquals(30.33, exif.latLong!![0], 0.01)
            assertTrue(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)!!.startsWith("2025:03"))
        }
    }

    /** Recently cleared shows the phone's own trash: dates, lengths, and the files themselves can still be opened. */
    @Test
    fun whatIsInTheTrashCanBeLookedAt() {
        org.junit.Assume.assumeTrue(Build.VERSION.SDK_INT >= 30)
        val image = photo(2)
        val video = insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "cleared-${System.nanoTime()}.mp4", "video/mp4", "DCIM/Camera/", 1_741_770_930_000, instrumentation.context.assets.open("dated.mp4").use { it.readBytes() })
        eventually("the video in the gallery") { Videos.list(context).any { it.uri.toUri().lastPathSegment == video.lastPathSegment && it.durationMs > 0 } }
        for (uri in listOf(image, video)) context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }, null, null)
        ClearedLog.record(context, listOf(image.toString(), video.toString()))
        val items = Cleared.list(context).filter { it.uri.toUri().lastPathSegment in listOf(image.lastPathSegment, video.lastPathSegment) }
        assertEquals(2, items.size)
        for (item in items) {
            assertTrue("$item", item.bytes > 0 && item.taken in 1_741_000_000_000..1_742_000_000_000 && Cleared.daysLeft(item) in 28..30)
            context.contentResolver.openInputStream(item.uri.toUri())!!.use { assertTrue(it.read() >= 0) }
        }
        assertTrue(items.first { it.video }.durationMs > 0)
        assertNotNull(runBlocking { Images.full(context, items.first { !it.video }.asPhoto(), 800) })
        // Not in the gallery any more: it is the real trash.
        assertTrue(Videos.list(context).none { it.uri.toUri().lastPathSegment == video.lastPathSegment })
        // Deleting the photo for good leaves the video where it is.
        val photo = items.first { !it.video }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val sender = MediaStore.createDeleteRequest(context.contentResolver, listOf(photo.uri.toUri())).intentSender
            scenario.onActivity { it.startIntentSenderForResult(sender, 78, null, 0, 0, 0) }
            allowAsked()
            eventually("the photo gone from the trash") { Cleared.list(context).none { it.uri == photo.uri } }
        }
        assertTrue(Cleared.list(context).any { it.uri == items.first { i -> i.video }.uri })
    }

    @Test
    fun savesAPhotoSmaller() {
        org.junit.Assume.assumeTrue("This phone writes HEIC", PhotoShrink.possible)
        val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        val random = java.util.Random(4)
        // Soft shapes with fine grain, like a photo.
        for (y in 0 until 1200) for (x in 0 until 1600) {
            val n = random.nextInt(14)
            bitmap.setPixel(x, y, Color.rgb((x / 8 + n) and 255, (y / 6 + n) and 255, ((x + y) / 14 + n) and 255))
        }
        val file = File(context.cacheDir, "big.jpg").apply { outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 98, it) } }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2025:03:10 11:00:00")
            setLatLong(30.33, 35.44)
            saveAttributes()
        }
        val name = "burst-${System.nanoTime()}.jpg"
        val uri = insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, name, "image/jpeg", "DCIM/Camera/", 1_741_600_000_000, file.readBytes())
        val photo = Photo(987_654, uri.toString(), name, "ready", null, null, null, "unreviewed", null, taken = 1_741_600_000_000, bytes = file.length(), source = "gallery", relativePath = "DCIM/Camera/")
        assertTrue("a copy was made", PhotoShrink.shrink(context, photo) {})
        val done = Replacements.all(context).single { it.original == 987_654L }
        assertTrue("smaller: ${done.copyBytes} of ${file.length()}", done.copyBytes in 1..(file.length() * 7 / 10))
        val copy = if (Build.VERSION.SDK_INT >= 29) MediaStore.setRequireOriginal(done.copy.toUri()) else done.copy.toUri()
        val exif = context.contentResolver.openInputStream(copy)!!.use { ExifInterface(it) }
        assertEquals("2025:03:10 11:00:00", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals(30.33, exif.latLong!![0], 0.01)
        Replacements.forget(context, listOf(done))
    }

    @Test
    fun loadsCodeFetchedIntoItsOwnFolder() {
        // The way the AI chip's files come: packed, unpacked into the app's folder, loaded from there.
        val lib = File(context.applicationInfo.nativeLibraryDir).listFiles()!!.first { it.name == "libtensorflowlite_gpu_jni.so" }
        val packed = File(context.cacheDir, "lib.gz").apply { outputStream().use { o -> java.util.zip.GZIPOutputStream(o).use { z -> lib.inputStream().use { it.copyTo(z) } } } }
        val out = File(context.filesDir, "chip-test.so").also { it.delete() }
        app.selects.mobile.ml.ChipFiles.unpack(packed, out)
        app.selects.mobile.ml.ChipFiles.load(out)
        out.delete()
    }
}
