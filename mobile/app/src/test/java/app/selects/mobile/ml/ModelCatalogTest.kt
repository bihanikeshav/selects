package app.selects.mobile.ml

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.selects.mobile.faces.FaceModels
import app.selects.mobile.ml.Accelerator.CPU
import app.selects.mobile.ml.Accelerator.GPU
import app.selects.mobile.ml.Accelerator.NPU
import java.io.File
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
class ModelCatalogTest {
    private val source = "https://example.org/models/models.json"
    private val json =
        """{"schema":1,"updated":"2026-12-12",
        "tiers":[{"id":"flagship","min_ram_gb":12,"like":"g3"},{"id":"mid","min_ram_gb":6,"like":"e1280"},{"id":"entry","min_ram_gb":0}],
        "chips":[{"id":"8g3","name":"Snapdragon 8 Gen 3","tier":"flagship","match":["SM8650","pineapple"]},
          {"id":"8sg3","name":"Snapdragon 8s Gen 3","tier":"flagship","match":["SM8635"],"like":"8g3"},
          {"id":"888","name":"Snapdragon 888","tier":"mid","match":["SM8350","lahaina"]},
          {"id":"g1","name":"Google Tensor","tier":"mid","match":["Tensor"],"like":"g3"},
          {"id":"g3","name":"Google Tensor G3","tier":"flagship","match":["Tensor G3"]},
          {"id":"e1280","name":"Exynos 1280","tier":"mid","match":["s5e8825"]}],
        "models":[{"id":"image","name":"Photos","purpose":"p","min_ram_gb":3,"input":{"kind":"image","width":224,"height":224},
          "builds":[{"version":"2-8g3","runtime":"onnx","main":"i.onnx","chips":["8g3"],"files":[{"name":"i.onnx","url":"https://files.example.org/i-8g3.onnx","sha256":"bb","bytes":5}]},
            {"version":"2","runtime":"tflite","main":"i.tflite","files":[{"name":"i.tflite","url":"i.tflite","sha256":"aa","bytes":10}]}],
          "speeds":[{"chip":"8g3","phone":"Galaxy S24","on":"npu","ms":10},{"chip":"8g3","phone":"Galaxy S24","on":"cpu","ms":170},{"chip":"8g3","phone":"Galaxy S24","on":"gpu","failed":true},
            {"chip":"888","phone":"Galaxy S21","on":"cpu","ms":277},{"chip":"888","phone":"Galaxy S21","on":"npu","ms":338},
            {"chip":"g3","phone":"Pixel 8","on":"gpu","ms":60},{"chip":"e1280","phone":"Galaxy A53","on":"cpu","ms":800}]},
         {"id":"words","name":"Words","min_ram_gb":4,"input":{"kind":"tokens","length":64},"builds":[{"version":"2","runtime":"tflite","main":"w.tflite","files":[]}]}]}"""

    private fun list(vararg names: String, ram: Int = 8) = ModelCatalog.parse(json, source, Device(names.toList(), ram))

    private fun image(vararg names: String, ram: Int = 8) = list(*names, ram = ram).models.first { it.id == "image" }

    @Test
    fun aChipGetsItsOwnBuildAndEveryoneElseTheGeneralOne() {
        assertEquals("2-8g3" to "onnx", image("SM8650-AC").let { it.version to it.runtime })
        assertEquals("https://files.example.org/i-8g3.onnx", image("SM8650").files.single().url)
        // Before Android 12 only the board's code name is there.
        assertEquals("2-8g3", image("pineapple", "qcom").version)
        for (name in listOf("SM8635", "s5e8825", "MT9999", "SM86501")) assertEquals(name, "2" to "tflite", image(name).let { it.version to it.runtime })
        assertEquals("https://example.org/models/i.tflite", image("MT9999").files.single().url)
    }

    @Test
    fun oneChipIsNotMistakenForAnother() {
        assertEquals("Google Tensor G3", list("Tensor G3").chip)
        assertEquals("Google Tensor", list("Tensor").chip)
        assertNull(list("Tensor G9").chip)
        assertNull(list("SM86501").chip)
    }

    @Test
    fun itRunsWhereItWasFastest() {
        assertEquals(listOf(NPU, CPU), image("SM8650").processors) // The GPU is known not to work.
        assertEquals(listOf(GPU, CPU), image("SM8350").processors) // Its AI chip was slower than its main processor.
        assertEquals(listOf(GPU, NPU, CPU), image("Tensor G3").processors)
    }

    @Test
    fun theSpeedComesFromTheClosestPhoneMeasured() {
        assertEquals(MeasuredSpeed("Galaxy S24", NPU, 10.0, same = true), image("SM8650").expected)
        assertEquals(MeasuredSpeed("Galaxy S24", NPU, 10.0, same = false), image("SM8635").expected)
        // An unknown chip goes by the phone's memory.
        assertEquals("Galaxy A53", image("MT9999", ram = 6).expected?.phone)
        assertEquals("Pixel 8", image("MT9999", ram = 16).expected?.phone)
        assertEquals("flagship", list("MT9999", ram = 16).tier)
        assertNull(image("MT9999", ram = 4).expected)
    }

    @Test
    fun aPhoneWithTooLittleMemoryIsNotOfferedTheModel() {
        assertEquals(listOf("image", "words"), list("SM8350", ram = 4).models.map { it.id })
        assertEquals(listOf("image"), list("SM8350", ram = 3).models.map { it.id })
        assertTrue(list("SM8350", ram = 2).models.isEmpty())
    }

    @Test
    fun aLaptopsOwnListStillWorks() {
        val old = """{"models":[{"id":"image","name":"n","version":"1","runtime":"onnx","main":"m.onnx","input":{"kind":"image"},"files":[{"name":"m.onnx","url":"image/m.onnx","sha256":"a","bytes":1}]}]}"""
        val spec = ModelCatalog.parse(old, ModelCatalog.OLD_SOURCE, Device(listOf("SM8650"), 12)).models.single()
        assertEquals("http://127.0.0.1:8765/image/m.onnx", spec.files.single().url)
        assertEquals(Accelerator.entries, spec.processors)
    }

    @Test
    fun phonesLeftOnTheOldAddressMoveToThePublicOne() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ModelStore(context)
        assertEquals(ModelCatalog.DEFAULT_SOURCE, store.source)
        assertTrue(store.stale())
        store.source = ModelCatalog.OLD_SOURCE
        assertEquals(ModelCatalog.DEFAULT_SOURCE, store.source)
        store.source = source
        store.saveCatalog(json)
        store.lastChecked = 1_000
        assertFalse(store.stale(now = 2_000))
        assertTrue(store.stale(now = 1_000 + 25 * 3_600_000L))
        // Another address: the list is asked for again.
        store.source = "https://elsewhere.org/models.json"
        assertTrue(store.stale(now = 2_000))
    }

    /** The list people's phones download, as it is in this repository. */
    @Test
    fun thePublishedListSuitsEveryPhone() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/models/models.json") }.firstOrNull { it.isFile }
        org.junit.Assume.assumeTrue("The list is not published yet", file != null)
        for ((names, ram) in listOf(listOf("SM8650") to 12, listOf("SM8350", "lahaina") to 8, listOf("s5e9945") to 8, listOf("Tensor G4") to 12, listOf("MT6789") to 6, listOf("made up") to 4)) {
            val list = ModelCatalog.parse(file!!.readText(), ModelCatalog.DEFAULT_SOURCE, Device(names, ram))
            assertEquals("$names", (Smarts.NEEDED_IMAGE_MODELS + Smarts.SIGLIP_TEXT + FaceModels.ALL).toSet(), list.models.map { it.id }.toSet())
            for (m in list.models) {
                assertTrue(m.id, m.files.any { it.name == m.main } && m.processors.last() == CPU)
                assertTrue(m.id, m.files.all { it.url.startsWith("https://github.com/bihanikeshav/selects/releases/download/models/") && it.sha256.length == 64 && it.bytes > 0 })
            }
            assertTrue(list.models.first { it.id == Smarts.SIGLIP_TEXT }.files.any { it.name == "tokenizer.json" })
        }
    }
}
