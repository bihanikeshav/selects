package app.selects.mobile.db

import androidx.test.core.app.ApplicationProvider
import app.selects.mobile.faces.FaceStore
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.Future
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** On the first launch several parts of the app open the same, not yet created, database at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StoreRaceTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun race(name: String, open: () -> Unit) {
        repeat(25) {
            context.deleteDatabase(name)
            val together = CyclicBarrier(4)
            val pool = Executors.newFixedThreadPool(4)
            try {
                (0 until 4).map<Int, Future<*>> { pool.submit { together.await(); open() } }.forEach { it.get() }
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test fun photos() = race("selects.db") { PhotoStore(context).use { it.catalog() } }

    @Test fun faces() = race(FaceStore.DB_NAME) { FaceStore(context).use { it.readableDatabase } }

    @Test fun texts() = race("texts.db") { TextStore(context).use { it.readableDatabase } }
}
