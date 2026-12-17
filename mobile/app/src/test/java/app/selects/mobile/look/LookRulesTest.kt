package app.selects.mobile.look

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.selects.mobile.db.LookRow
import app.selects.mobile.db.LookStore
import app.selects.mobile.db.Photo
import app.selects.mobile.db.PhotoStore
import app.selects.mobile.cleanup.Cleanup
import app.selects.mobile.cull.Culling
import app.selects.mobile.cull.FaceSig
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Selection
import app.selects.mobile.cull.Strictness

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LookRulesTest {
    private fun photo(id: Long) = Photo(id, "content://media/external/images/media/$id", "$id.jpg", "ready", null, 70, null, "unreviewed", null, taken = 1_000_000_000 + id * 60_000, bytes = 100, source = "gallery", detail = .01, clipped = 0.0, aspect = 1.5)

    private val face = FaceSig(1, false, .4f, .3f, .2f, .3f, .1f, 200)

    private fun signals(look: Look, quality: Float? = .6f, tags: Map<String, Float> = emptyMap(), faces: List<FaceSig> = emptyList()) =
        PhotoSignals(quality = quality, look = look, subjectSharp = look.subjectSharp, tags = tags, faceList = faces, faces = faces.size)

    private fun fails(s: PhotoSignals, strictness: Strictness = Strictness.BALANCED) = Culling.failure(photo(1), s, strictness, true)

    private val good = Look(.95f, 0f, 0f, .3f)

    @Test
    fun aBlurredFaceIsAFaultOnASharpBackground() {
        val look = good.copy(face = .15f, faceArea = .06f)
        assertEquals("Face is blurred", fails(signals(look, faces = listOf(face)))!!.reason)
        assertNull("someone else is sharp", fails(signals(look.copy(others = .9f), faces = listOf(face))))
        assertNull("too small to matter", fails(signals(look.copy(faceArea = .001f), faces = listOf(face))))
    }

    @Test
    fun aTinyFaceDoesNotHideABlurredPhoto() {
        val tiny = Look(.2f, 0f, 0f, 0f, face = .2f, faceArea = .0025f)
        assertEquals("Blurry", fails(signals(tiny, quality = null))!!.reason)
        val photos = listOf(photo(1), photo(2))
        val s = mapOf(1L to signals(tiny.copy(focus = .9f, face = .1f)), 2L to signals(tiny.copy(focus = .5f, face = .6f)))
        assertEquals(1L, Selection.rank(photos, Selection.model(photos, s)).photos.first().id)
    }

    @Test
    fun aBlurredBackgroundIsNot() {
        val portrait = Look(.5f, .5f, 0f, 0f, face = .9f, faceArea = .06f)
        assertNull(fails(signals(portrait, quality = .16f, faces = listOf(face))))
        assertFalse(Selection.soft(photo(1), signals(portrait, quality = .2f, faces = listOf(face))))
    }

    @Test
    fun shakeFogAndSmears() {
        assertEquals("Motion blur", fails(signals(good.copy(motion = .8f)))!!.reason)
        assertNull("a mountain in fog", fails(signals(Look(.84f, 0f, 0f, .6f), quality = .38f)))
        assertNull("a plain sky has nothing to be sharp", fails(signals(Look(.17f, .18f, 0f, .4f), quality = .58f)))
        assertTrue("only the model sees this one", fails(signals(good, quality = .1f))!!.severe)
    }

    @Test
    fun darkAndBrightAreTheOwnersChoice() {
        val dark = good.copy(under = 3f)
        assertNull("no tags: it may be night", fails(signals(dark)))
        val f = fails(signals(dark, tags = mapOf("city" to .9f)))!!
        assertEquals("About 3 stops too dark" to false, f.reason to f.severe)
        assertNull(fails(signals(dark, tags = mapOf("night" to .9f))))
        assertNull(fails(signals(dark, tags = mapOf("silhouette" to .9f))))
        assertEquals("About 2 stops too bright", fails(signals(good.copy(over = 2.2f)))!!.reason)
    }

    @Test
    fun theSharperFaceLeadsABurst() {
        val photos = listOf(photo(1), photo(2))
        val s = mapOf(1L to signals(good.copy(focus = .99f, face = .2f, faceArea = .06f), faces = listOf(face)), 2L to signals(good.copy(focus = .9f, face = .9f, faceArea = .06f), faces = listOf(face)))
        assertEquals(2L, Selection.rank(photos, Selection.model(photos, s)).photos.first().id)
    }

    @Test
    fun aProfileDoesNotBeatAFrontalFaceForItsHarderEdges() {
        val photos = listOf(photo(1), photo(2))
        val front = signals(good.copy(face = .62f, faceArea = .06f), faces = listOf(face.copy(eyesClosed = .05f)))
        val side = signals(good.copy(face = .95f, faceArea = .06f), faces = listOf(face.copy(eyesClosed = .05f)))
        assertTrue("Sharpest" !in Selection.rank(photos, Selection.model(photos, mapOf(1L to front, 2L to side))).why.getValue(2))
    }

    @Test
    fun cleanUpListsBlurredFacesAndLeavesSharpOnes() {
        val photos = (1L..4L).map { photo(it * 100).copy(taken = it * 100_000_000, detail = if (it == 4L) .0001 else .01, clipped = .1) }
        val looks = mapOf(100L to good, 200L to good.copy(face = .1f, faceArea = .06f), 300L to good.copy(motion = .8f), 400L to good.copy(focus = .9f))
        val pile = Cleanup.suggestions(photos, tagsOf = { emptyMap() }, looks = looks).single { it.kind == Cleanup.LOW_DETAIL }
        assertEquals(mapOf(200L to "Face is blurred", 300L to "Motion blur"), pile.why)
    }

    @Test
    fun notesSayWhatWasMeasured() {
        fun lines(s: PhotoSignals?, l: Look?, tilt: Double? = null) = LookNotes.of(s, l, tilt).map { "${it.about}: ${it.text}" }
        assertEquals(
            listOf("Type: Portrait", "Focus: Face is blurred. Background is sharp.", "Light: About 2 stops too dark", "Eyes: Closed", "Horizon: Tilts 4°"),
            lines(signals(good, faces = listOf(face.copy(eyesClosed = .9f))), good.copy(face = .1f, faceArea = .06f, under = 2.1f), -4.2),
        )
        assertEquals(listOf("Type: Landscape", "Focus: Sharp", "Light: Good", "Horizon: Level"), lines(signals(good, tags = mapOf("landscape" to .9f)), good, .4))
        assertEquals(listOf("Type: Night", "Focus: Sharp", "Light: Dark"), lines(signals(good, tags = mapOf("night" to .9f)), good.copy(under = 3f)))
        assertTrue(lines(null, null).isEmpty())
    }

    @Test
    fun measurementsAreKeptUntilThePhotoChanges() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PhotoStore(context).use { store ->
            fun put(modified: Long) = store.writableDatabase.execSQL("INSERT OR REPLACE INTO photos(id,uri,name,status,source,album_id,modified,present) VALUES(5,'content://media/external/images/media/5','a.jpg','ready','gallery','cam',$modified,1)")
            put(10)
            val looks = LookStore(store)
            fun todo(known: Map<Long, Long> = emptyMap()) = looks.missing(setOf("cam")) { known }.map { it.id }
            assertEquals(listOf(5L), todo())
            val look = good.copy(face = .5f, faceArea = .02f)
            looks.save(listOf(LookRow(5, 10, look, 1.5, false)))
            assertEquals(LookRow(5, 10, look, 1.5, false), looks.load(listOf(5))[5])
            assertTrue(todo().isEmpty())
            assertEquals("its faces were found since", listOf(5L), todo(mapOf(5L to 10L)))
            assertTrue("faces of an older file", todo(mapOf(5L to 9L)).isEmpty())
            looks.save(listOf(LookRow(5, 10, null, null, false)))
            assertEquals("could not be read this time", look, looks.load(listOf(5))[5]?.look)
            LookStore.forget(store.writableDatabase, 5)
            assertEquals("forgotten", listOf(5L), todo())
            looks.save(listOf(LookRow(5, 10, look, 1.5, false)))
            put(11)
            assertEquals("the file changed", listOf(5L), todo())
            assertTrue(looks.load(listOf(5)).isEmpty())
        }
    }
}
