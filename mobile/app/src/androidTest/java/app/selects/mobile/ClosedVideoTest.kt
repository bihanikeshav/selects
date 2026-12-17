package app.selects.mobile

import app.selects.mobile.util.writeWhole
import android.content.ContentValues
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import app.selects.mobile.gallery.GallerySave
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.video.Replacements
import app.selects.mobile.video.ShrinkTo
import app.selects.mobile.video.Videos

/**
 * Making videos smaller, with the app closed half way. The two halves are run one after the other
 * by scripts/old_android_check.sh; the app is stopped between them. Not for a phone in use.
 */
@RunWith(AndroidJUnit4::class)
class ClosedVideoTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val notes = File(context.filesDir, "closed-test.txt")
    private val log = File(context.filesDir, "job-${VideoShrinkWorker.WORK}.json")

    @Before
    fun allow() = MediaAccess.permissions().forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }

    private fun eventually(what: String, seconds: Int = 180, every: Long = 100, done: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!done()) {
            assertTrue("Timed out: $what", System.currentTimeMillis() < end)
            Thread.sleep(every)
        }
    }

    private fun add(name: String, asset: String): Long {
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                GallerySave.place(this, "DCIM/Camera/")
            }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
        context.contentResolver.openOutputStream(uri)!!.use { out -> instrumentation.context.assets.open(asset).use { it.copyTo(out) } }
        GallerySave.finish(context, uri)
        val id = uri.lastPathSegment!!.toLong()
        eventually("$name in the gallery") { Videos.list(context).any { it.id == id && it.durationMs > 0 && it.width > 0 } }
        return id
    }

    private fun item() = runCatching { JSONObject(log.readText()).getLong("item") }.getOrDefault(-1)

    @Test
    fun startsAndIsClosed() {
        val tag = "closed-${System.nanoTime()}"
        val first = add("$tag-a.mp4", "wide.mp4")
        val second = add("$tag-b.mp4", "dated.mp4")
        VideoShrinkWorker.shrink(context, listOf(first, second), ShrinkTo.P480)
        eventually("the second video begun") { item() == second }
        val copy = Replacements.all(context).first { it.original == first }.copy
        assertTrue("the second is not done", Replacements.all(context).none { it.original == second })
        // As if it was closed while saving: a copy that is there, but was never noted.
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$tag-half.mp4")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                GallerySave.place(this, "DCIM/Camera/")
            }
        val half = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
        context.contentResolver.openOutputStream(half)!!.use { it.write(ByteArray(1000)) }
        notes.writeText(listOf(tag, first, second, copy, half).joinToString("\n"))
        val state = JSONObject(log.readText())
        assertEquals("still on the second", second, state.getLong("item"))
        writeWhole(log, state.put("copy", half.toString()).toString())
    }

    @Test
    fun goesOnWhereItWas() {
        val (tag, first, second, copy, half) = notes.readLines()
        // Nobody asks for it again: the job comes back by itself when the app starts.
        eventually("the second video's copy") { Replacements.all(context).any { it.original == second.toLong() } }
        eventually("the job's end") { !log.exists() }
        assertEquals("the first is not made again", copy, Replacements.all(context).first { it.original == first.toLong() }.copy)
        val left = context.contentResolver.query(half.toUri(), arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count } ?: 0
        assertEquals("the half copy is gone", 0, left)
        eventually("every copy in the gallery") { Videos.list(context).count { it.name.startsWith(tag) && it.bytes > 0 } >= 4 }
        val all = Videos.list(context).filter { it.name.startsWith(tag) }.map { it.name }
        assertEquals("two originals and one copy of each: $all", 4, all.size)
    }
}
