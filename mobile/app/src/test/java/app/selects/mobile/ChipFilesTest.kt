package app.selects.mobile

import androidx.test.core.app.ApplicationProvider
import app.selects.mobile.ml.ChipFiles
import app.selects.mobile.ml.Fetch
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChipFilesTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val list = ChipFiles.parse(context.assets.open("chip-files.json").use { it.readBytes().decodeToString() })

    private fun names(vararg chip: String) = ChipFiles.wanted(list.files, chip.toList()).map { it.name }.toSet()

    @Test
    fun aPhoneFetchesOnlyItsOwnChipsFiles() {
        assertEquals(setOf("libQnnHtpPrepare.so", "libQnnHtpV75Skel.so", "libQnnHtpV75Stub.so"), names("SM8650", "pineapple"))
        assertEquals(setOf("libQnnHtpPrepare.so", "libQnnHtpV79Skel.so", "libQnnHtpV79Stub.so"), names("SM8750-AC"))
        assertEquals("before Android 12 only the board is known", setOf("libQnnHtpPrepare.so", "libQnnHtpV68Skel.so", "libQnnHtpV68Stub.so"), names("lahaina"))
        assertTrue(names("Tensor G3").isEmpty())
        assertTrue(names("s5e8825", "s5e8825").isEmpty())
        assertTrue(ChipFiles.wanted(list.files, listOf("SM8650")).sumOf { it.bytes } < 45_000_000)
    }

    @Test
    fun theListGoesWithTheLibrariesTheAppIsBuiltWith() {
        val gradle = listOf("build.gradle.kts", "app/build.gradle.kts").map(::File).first { it.isFile && "qnn-runtime" in it.readText() }.readText()
        assertTrue("Run scripts/chip_files.py", "qnn-runtime:${list.version}" in gradle)
        assertTrue(list.files.all { list.version in it.url && it.url.startsWith("https://") && it.sha256.length == 64 })
    }

    @Test
    fun aPhoneWithAnotherChipIsLeftAlone() {
        assertFalse(ChipFiles.usable(context))
        assertFalse(ChipFiles.missing(context))
    }

    @Test
    fun unpacksAWholeFile() {
        val data = ByteArray(300_000) { (it * 31 % 251).toByte() }
        val packed = File(context.cacheDir, "a.gz").apply { outputStream().use { o -> GZIPOutputStream(o).use { it.write(data) } } }
        assertTrue(Fetch.matches(packed, MessageDigest.getInstance("SHA-256").digest(packed.readBytes()).joinToString("") { "%02x".format(it) }))
        assertFalse(Fetch.matches(packed, "0".repeat(64)))
        val out = File(context.cacheDir, "a.so")
        ChipFiles.unpack(packed, out)
        assertArrayEquals(data, out.readBytes())
        // Cut short: nothing is left that could pass for the file.
        out.setWritable(true)
        out.delete()
        packed.writeBytes(packed.readBytes().let { it.copyOf(it.size / 2) })
        assertTrue(runCatching { ChipFiles.unpack(packed, out) }.isFailure)
        assertFalse(out.exists())
        assertNull(ChipFiles.generation(listOf("SM6225")))
    }
}
