package app.selects.mobile.faces

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Clusters real face embeddings through FaceStore and FaceWorker.cluster, as the app does.
 * Skipped unless SELECTS_FACES_TSV points to a file of lines:
 * face id, photo name, px, score, yaw, comma-separated embedding.
 * Output: build/faces-report.tsv (face id, photo, person number or blank) and a summary on stdout.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FaceClusteringReport {
    @Test
    fun clusterRealFaces() {
        val source = System.getenv("SELECTS_FACES_TSV")?.let(::File)
        assumeTrue(source?.isFile == true)
        val context: Context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase("faces-report.db")
        val rows = source!!.readLines().filter { it.isNotBlank() }.map { it.split('\t') }
        val photos = rows.map { it[1] }.distinct().withIndex().associate { (i, name) -> name to i + 1L }
        FaceStore(context, "faces-report.db").use { store ->
            val byPhoto = rows.groupBy { photos.getValue(it[1]) }
            val started = System.nanoTime()
            // Arrive in batches, as the worker saves them, with a light pass every few hundred photos.
            byPhoto.entries.chunked(400).forEach { chunk ->
                store.save(
                    chunk.map { (photo, faces) ->
                        PhotoFaces(photo, 1, faces.map { f ->
                            val e = f[5].split(',').map { it.toFloat() }.toFloatArray()
                            NewFace(0f, 0f, 0.1f, 0.1f, f[3].toFloat(), f[2].toInt(), f[4].toFloat(), e, null, null, null, null, null)
                        })
                    }
                )
                FaceWorker.cluster(store, refine = false)
            }
            FaceWorker.cluster(store, refine = true)
            val ms = (System.nanoTime() - started) / 1e6
            val people = store.people()
            println("faces=${rows.size} photos=${photos.size} people shown=${people.size} all=${store.people(all = true).size} in %.0f ms".format(ms))
            println("shown: " + people.joinToString { "${it.name}=${it.faces}" })
            val numbers = store.people(all = true).associate { it.id to (it.number?.toString() ?: "") }
            val faces = store.faces(photos.values)
            val names = photos.entries.associate { (k, v) -> v to k }
            File("build/faces-report.tsv").printWriter().use { out ->
                faces.values.flatten().sortedBy { it.id }.forEach { f -> out.println("${f.id}\t${names[f.photoId]}\t${f.personId?.let { numbers[it] } ?: ""}") }
            }
        }
    }

    /**
     * Regroups a copy of the phone's faces.db (SELECTS_FACES_DB) with the current grouping, as the
     * app will on first start. Prints the people and writes build/faces-regroup.tsv
     * (face id, photo id, old person number, new person number).
     */
    @Test
    fun regroupPhoneDatabase() {
        val source = System.getenv("SELECTS_FACES_DB")?.let(::File)
        assumeTrue(source?.isFile == true)
        val context: Context = ApplicationProvider.getApplicationContext()
        val target = context.getDatabasePath("faces-regroup.db")
        target.parentFile!!.mkdirs()
        source!!.copyTo(target, overwrite = true)
        FaceStore(context, "faces-regroup.db").use { store ->
            val before = store.clusterFaces().associate { it.id to it.personId }
            val numbersBefore = store.people(all = true).associate { it.id to (it.number?.toString() ?: "") }
            val started = System.nanoTime()
            FaceWorker.cluster(store, refine = true)
            val ms = (System.nanoTime() - started) / 1e6
            val people = store.people()
            println("regrouped ${before.size} faces in %.0f ms: people shown=${people.size}".format(ms))
            println("shown: " + people.take(40).joinToString { "${it.name}=${it.faces}" })
            val numbers = store.people(all = true).associate { it.id to (it.number?.toString() ?: "") }
            File("build/faces-regroup.tsv").printWriter().use { out ->
                store.clusterFaces().forEach { f ->
                    out.println("${f.id}	${f.photoId}	${before[f.id]?.let { numbersBefore[it] } ?: ""}	${f.personId?.let { numbers[it] } ?: ""}")
                }
            }
        }
    }
}
