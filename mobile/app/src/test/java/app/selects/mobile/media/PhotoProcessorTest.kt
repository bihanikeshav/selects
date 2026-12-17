package app.selects.mobile.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import app.selects.mobile.db.PhotoStore

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoProcessorTest {
    @Test
    fun analyzesARealImageWithoutChangingTheOriginalOrTheDecision() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("selects.db")
        val source = File(context.filesDir, "日本旅行.jpg")
        val bitmap = Bitmap.createBitmap(1280, 640, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xff789abc.toInt())
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bitmap.recycle()
        val original = source.readBytes()
        try {
            PhotoStore(context).use { store ->
                store.add(Uri.fromFile(source).toString(), source.name)
                val photo = store.nextQueued()!!
                store.decide(photo.id, "keep")
                val preview =
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(original))) {
                        decoder,
                        _,
                        _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setTargetSize(640, 320)
                    }
                val (quality, signature) = PhotoAnalysis.analyze(preview)
                preview.recycle()
                store.completeBatch(listOf(Triple(photo.id, quality, signature)))
                val result = store.photos().single()
                assertEquals("ready", result.status)
                assertEquals("keep", result.decision)
                assertNotNull(result.score)
                assertNull(result.preview)
                assertNotNull(result.visualHash)
                assertEquals(2.0, result.aspect, 0.0)
                assertEquals(0, store.queueRepairs())
                assertNull(store.nextQueued())
                // Analyzed photos are not queued again.
                store.queueAnalysis(listOf(photo.id))
                assertNull(store.nextQueued())
                assertArrayEquals(original, source.readBytes())
            }
        } finally {
            source.delete()
        }
    }
}
