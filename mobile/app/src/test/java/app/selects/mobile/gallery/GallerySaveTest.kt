package app.selects.mobile.gallery

import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore.MediaColumns
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class GallerySaveTest {
    @Suppress("DEPRECATION") private val root = Environment.getExternalStorageDirectory()

    private fun placed() =
        ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, "Jordan 01.jpg")
            GallerySave.place(this, "Pictures/Selects/")
        }

    @Test
    fun android9GetsAFullPathAndNeverWritesOver() {
        val first = placed()
        assertEquals(File(root, "Pictures/Selects/Jordan 01.jpg").path, first.getAsString(MediaColumns.DATA))
        File(first.getAsString(MediaColumns.DATA)).writeText("mine")
        assertEquals(File(root, "Pictures/Selects/Jordan 01 (1).jpg").path, placed().getAsString(MediaColumns.DATA))
    }

    @Test
    @Config(sdk = [35])
    fun newerAndroidGetsTheFolder() {
        val values = placed()
        assertEquals("Pictures/Selects/", values.getAsString(MediaColumns.RELATIVE_PATH))
        assertNull(values.getAsString(MediaColumns.DATA))
    }

    @Test
    fun foldersReadTheSameAsOnNewerAndroid() {
        assertEquals("DCIM/Camera/", GallerySave.folderOf(root.path + "/DCIM/Camera/a.jpg"))
        assertEquals("DCIM/Camera/", GallerySave.folderOf("/storage/1234-5678/DCIM/Camera/a.jpg"))
        assertEquals("", GallerySave.folderOf(root.path + "/a.jpg"))
        assertEquals("", GallerySave.folderOf(null))
    }

    @Test
    fun onlyAndroid9AsksToSave() {
        assertTrue("android.permission.WRITE_EXTERNAL_STORAGE" in MediaAccess.permissions())
        assertEquals("android.permission.READ_EXTERNAL_STORAGE", MediaAccess.permissions().first())
    }
}
