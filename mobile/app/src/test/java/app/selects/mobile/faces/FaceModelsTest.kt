package app.selects.mobile.faces

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.selects.mobile.ml.ModelStore
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FaceModelsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = ModelStore(context)

    @After fun cleanup() { store.root.deleteRecursively() }

    private fun listed(id: String) =
        """{"id":"$id","name":"$id","min_ram_gb":0,"input":{"kind":"image","width":1024,"height":1024},"builds":[{"version":"2026.12","runtime":"tflite","main":"$id.tflite","files":[]}]}"""

    private fun install(id: String, version: String, file: String) {
        store.dir(id, version).mkdirs()
        File(store.dir(id, version), file).writeText("model")
        File(store.root, "$id/installed").writeText(version)
    }

    @Test
    fun anEarlierBuildUnderAnotherNameIsStillUsed() {
        store.saveCatalog("""{"updated":"","models":[${FaceModels.ALL.joinToString(",", transform = ::listed)}]}""")
        assertFalse(FaceModels.ready(context))
        install(FaceModels.DETECT, "2026.10.1-fp32-tflite", "face_detect.tflite")
        install(FaceModels.EMBED, "2026.10.1-fp16-ctx", "face_embed.onnx")
        assertTrue(FaceModels.ready(context))
        val (spec, file) = FaceModels.installed(context).getValue(FaceModels.EMBED)
        assertEquals("onnx", spec.runtime)
        assertEquals("face_embed.onnx", file.name)
    }
}
