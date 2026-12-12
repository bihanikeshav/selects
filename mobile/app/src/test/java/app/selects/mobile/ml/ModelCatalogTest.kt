package app.selects.mobile.ml

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelCatalogTest {
    private val source = "https://example.org/releases/download/models/models.json"
    private val json =
        """{"updated":"2026-12-12","models":[{"id":"siglip2-image","name":"Photo search","purpose":"p","version":"2","runtime":"tflite","main":"image.tflite",
        "input":{"kind":"image","width":224,"height":224},"files":[{"name":"image.tflite","url":"image.tflite","sha256":"aa","bytes":10}],
        "variants":[{"chips":["SM8650"],"version":"2-sm8650","runtime":"onnx","main":"image.onnx","files":[{"name":"image.onnx","url":"image-sm8650.onnx","sha256":"bb","bytes":5}]}]}]}"""

    @Test
    fun aPhoneGetsTheBuildForItsChipAndEveryoneElseTheGeneralOne() {
        fun spec(chip: String) = ModelCatalog.parse(json, source, chip).models.single()
        assertEquals("2-sm8650" to "onnx", spec("SM8650").let { it.version to it.runtime })
        assertEquals("2-sm8650", spec("SM8650-AC").version)
        for (chip in listOf("", "SM8750", "s5e9945", "MT6989", "Tensor G4")) assertEquals(chip, "2" to "tflite", spec(chip).let { it.version to it.runtime })
        // What goes in stays the model's own.
        assertEquals(224, spec("SM8650").input.width)
        assertEquals("https://example.org/releases/download/models/image-sm8650.onnx", spec("SM8650").files.single().url)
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
        // Another address: the list is asked for again, and its files still resolve against its own.
        store.source = "https://elsewhere.org/models.json"
        assertTrue(store.stale(now = 2_000))
        assertTrue(store.catalog()!!.models.single().files.single().url.startsWith("https://example.org/"))
    }
}
