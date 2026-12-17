package app.selects.mobile.cleanup

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.selects.mobile.db.Photo
import app.selects.mobile.media.Raws
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.video.Replacements
import app.selects.mobile.story.StoryBudget

/** The safety rules of Clean up: what is never suggested, what needs real evidence, what may go. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CleanupSafetyTest {
    private val day = 86_400_000L

    private fun photo(
        id: Long,
        sha: String? = null,
        color: String = "444444",
        hash: String = "1",
        album: String = "Camera",
        albumId: String = "camera",
        taken: Long = 1_000,
        aspect: Double = 1.5,
        score: Int? = (100 - id).toInt(),
        detail: Double = .01,
    ) =
        Photo(
            id, "content://media/external/images/media/$id", "$id.jpg", "ready", null, score, null, "unreviewed", null,
            taken = taken, album = album, albumId = albumId, bytes = 100, source = "gallery", sha = sha,
            visualHash = hash, visual = color.repeat(64), detail = detail, clipped = 0.0, aspect = aspect,
        )

    // Bug 5: favourites, Best photos and "never suggest" are never suggested.

    @Test
    fun protectedPhotosAreNeverSuggestedButCanStayAsKeeper() {
        val groups = Cleanup.suggestions(listOf(photo(1, "same"), photo(2, "same"), photo(3, "same")), protected = setOf(2L, 3L))
        // 2 and 3 are protected: only 1 may go.
        val exact = groups.single { it.kind == Cleanup.EXACT }
        assertTrue(exact.candidates.none { it.id in setOf(2L, 3L) })
        // The groups carry the photo as it is, not a "kept" stand-in.
        assertEquals("unreviewed", exact.keeper!!.decision)
        val blurry = Cleanup.suggestions(listOf(photo(4, detail = .00001), photo(5, detail = .00001)), protected = setOf(5L))
        assertEquals(listOf(4L), blurry.single().candidates.map { it.id })
    }

    @Test
    fun protectedPhotosStayOutOfJunkNotesAndStoryPiles() {
        val wa = photo(1, album = "WhatsApp Images", albumId = "wa").copy(relativePath = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/")
        val tags = mapOf(1L to mapOf("meme" to 0.9f))
        assertEquals(1, Cleanup.junk(listOf(wa), tags).size)
        assertTrue(Cleanup.junk(listOf(wa), tags, protected = setOf(1L)).isEmpty())
        val text = mapOf(1L to "PAN card INCOME TAX DEPARTMENT ABCDE1234F")
        val withText = Cleanup.notes(listOf(wa), text, { null })
        val protectedText = Cleanup.notes(listOf(wa), text, { null }, protected = setOf(1L))
        assertEquals(1, withText.size)
        assertTrue(protectedText.isEmpty())
        val photos = (1L..8L).map { photo(it, taken = it * 60_000) }
        val e = floatArrayOf(1f, 0f)
        val trip = StoryBudget.Trip("k", "T", photos, setOf(1L), emptySet())
        assertEquals(7, StoryBudget.piles(listOf(trip), { e }).single().candidates.size)
        assertEquals(5, StoryBudget.piles(listOf(trip), { e }, protected = setOf(2L, 3L)).single().candidates.size)
        assertTrue(StoryBudget.piles(listOf(trip), { e }).single().why.values.all { it.startsWith("Repeats a Best photo") })
    }

    @Test
    fun allowedSelectionNeverClearsAProtectedPhoto() {
        val pile = CleanupGroup(Cleanup.SCREENSHOTS, null, listOf(photo(1), photo(2)))
        assertEquals(listOf(1L), Cleanup.allowedSelection(listOf(pile), setOf(1, 2), protected = setOf(2L)).map { it.id })
    }

    // Bug 6: a RAW's JPEG twin is the same shot, same folder, taken together.

    @Test
    fun rawTwinMustShareFolderAndCaptureTime() {
        val now = 400 * day
        fun p(id: Long, name: String, path: String, taken: Long) =
            Photo(id, "content://media/external/images/media/$id", name, "ready", null, null, null, "unreviewed", null, taken = taken, source = "gallery", relativePath = path, bytes = 30_000_000)
        val t = now - 100 * day
        val raw = p(1, "20240417_193119.dng", "DCIM/Camera/", t)
        val twin = p(2, "20240417_193119.jpg", "DCIM/Camera/", t + 800)
        assertEquals(listOf(1L), Raws.split(listOf(raw, twin), emptySet(), now).withCopy.map { it.id })
        // Same name in another folder: not its twin.
        val elsewhere = p(3, "20240417_193119.jpg", "Pictures/Other phone/", t)
        assertTrue(Raws.split(listOf(raw, elsewhere), emptySet(), now).withCopy.isEmpty())
        // Same folder, same name, taken a minute apart: not the same shot.
        val later = p(4, "20240417_193119.jpg", "DCIM/Camera/", t + 60_000)
        assertTrue(Raws.split(listOf(raw, later), emptySet(), now).withCopy.isEmpty())
        // Unknown capture time never counts.
        assertTrue(Raws.split(listOf(raw.copy(taken = 0), twin.copy(taken = 0)), emptySet(), now).withCopy.isEmpty())
        // A protected RAW stays out.
        assertTrue(Raws.split(listOf(raw, twin), emptySet(), now, protected = setOf(1L)).withCopy.isEmpty())
    }

    // Bug 7: "Saved twice" needs near-certain evidence.

    @Test
    fun savedTwiceNeedsSameShapeNearIdenticalHashAndColours() {
        val camera = photo(1)
        // Another folder, same pixels: a re-save.
        assertTrue(Cleanup.resaved(camera, photo(2, album = "WhatsApp Images", albumId = "wa")))
        // A different shape is not the same picture.
        assertFalse(Cleanup.resaved(camera, photo(3, album = "WhatsApp Images", albumId = "wa", aspect = 1.33)))
        // Fingerprint more than 2 bits apart: only similar.
        assertFalse(Cleanup.resaved(camera, photo(4, album = "WhatsApp Images", albumId = "wa", hash = "f")))
        // Months later with colours only roughly alike: the same view on another day.
        assertFalse(Cleanup.resaved(camera, photo(5, taken = 1_000 + 90 * day, color = "505050")))
        assertTrue(Cleanup.resaved(camera, photo(6, taken = 1_000 + 90 * day)))
    }

    @Test
    fun lookalikesThatAreNotResavesAreLeftAlone() {
        val camera = photo(1)
        val sameViewLater = photo(2, taken = 1_000 + 30 * day, color = "505050")
        val groups = Cleanup.suggestions(listOf(camera, sameViewLater))
        assertTrue(groups.none { it.kind == Cleanup.RESAVED || it.kind == Cleanup.SIMILAR })
        val resave = photo(3, album = "WhatsApp Images", albumId = "wa", taken = 1_000 + 30 * day)
        val g = Cleanup.suggestions(listOf(camera, resave)).single { it.kind == Cleanup.RESAVED }
        assertEquals("Also in Camera · 30 days later", g.why[3L])
    }

    // Bug 8 and reasons.

    @Test
    fun samsungsBurstPickLeadsItsSet() {
        val a = photo(1, score = 90)
        val best = photo(2, score = 60, taken = 1_400).copy(burstBest = true, burstId = "b")
        val group = Cleanup.suggestions(listOf(a, best)).single { it.kind == Cleanup.SIMILAR }
        assertEquals(2L, group.keeper!!.id)
        assertEquals("Same second", group.why[1L])
        assertTrue("Camera's pick" in Cleanup.keeperReasons(group.keeper!!, group.candidates))
    }

    @Test
    fun keeperReasonsUseEyesWhenRead() {
        val keeper = photo(1, detail = .02)
        val blink = photo(2, detail = .01)
        val s = mapOf(1L to PhotoSignals(faces = 2, eyesClosed = 0), 2L to PhotoSignals(faces = 2, eyesClosed = 1))
        assertEquals(listOf("Eyes open", "Sharpest", "Highest rated"), Cleanup.keeperReasons(keeper, listOf(blink)) { s[it] })
    }

    @Test
    fun everyPileSaysWhy() {
        val now = 200 * day
        val shot = photo(1).copy(album = "Screenshots", relativePath = "DCIM/Screenshots/", taken = now - 94 * day, visualHash = null)
        val soft = photo(2, detail = .00001)
        val groups = Cleanup.suggestions(listOf(shot, soft, photo(3, color = "888888", hash = "ff00ff00")), now)
        assertEquals("Screenshot, 94 days old", groups.single { it.kind == Cleanup.SCREENSHOTS }.why[1L])
        assertTrue(groups.single { it.kind == Cleanup.LOW_DETAIL }.why[2L]!!.endsWith("% detail"))
        assertEquals("4% detail", Cleanup.lowDetailWhy(0.00004, 0.001))
    }

    // Regret check.

    @Test
    fun regretCheckShowsTheMostKeeperLikePhotosFirst() {
        val plain = (1L..8L).map { photo(it, score = 40) }
        val good = photo(20, score = 85)
        val people = photo(21, score = 60)
        val picks = Cleanup.regretPicks(plain + good + people, 3) { if (it == 21L) PhotoSignals(faces = 3) else null }
        assertEquals(listOf(20L, 21L), picks.take(2).map { it.id })
        assertEquals(3, picks.size)
        // Nothing to go on (no score, never read): nothing to warn about.
        assertTrue(Cleanup.regretPicks(listOf(photo(30, score = null)), 6).isEmpty())
    }

    // Protection memory.

    @Test
    fun neverSuggestIsRememberedByIdAndContentAndCanBeTakenBack() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val a = photo(1, sha = "abc")
        CleanupSpared.protect(context, listOf(a))
        val spared = CleanupSpared.read(context)
        assertTrue(spared.has(a))
        // Re-indexed under a new id, the same file is still recognised.
        assertTrue(spared.has(a.copy(id = 77)))
        val pile = listOf(CleanupGroup(Cleanup.LOW_DETAIL, null, listOf(a.copy(id = 77), photo(2))))
        assertEquals(listOf(2L), CleanupSpared.apply(pile, spared, emptyMap()).single().candidates.map { it.id })
        assertEquals(listOf(1L), CleanupSpared.protectedIn(spared, listOf(a, photo(2))).map { it.id })
        CleanupSpared.unprotect(context, listOf(a))
        assertFalse(CleanupSpared.read(context).has(a))
    }

    // Bugs 1-4: replaced originals.

    @Test
    fun onlyRawOriginalsHaveAPhotoRow() {
        val video = Replacements.Done(555, "content://media/external/video/media/555", "c", 10, Replacements.VIDEO)
        val cut = Replacements.Done(556, "content://media/external/video/media/556", "c", 10, Replacements.CUT)
        val raw = Replacements.Done(7, "content://media/external/images/media/900", "c", 10, Replacements.RAW)
        // A video's MediaStore id must never hide the photo row with the same number.
        assertEquals(listOf(7L), Replacements.photoRowIds(listOf(video, cut, raw)))
    }

    @Test
    fun cutsAreTheirOwnKindAndOnlyConfirmedOnesGo() {
        val legacy = Replacements.Done(1, "u", "c", 10, Replacements.VIDEO)
        assertTrue(Replacements.withKnownKind(legacy, "VID_1 cut.mp4").isCut)
        assertFalse(Replacements.withKnownKind(legacy, "VID_1 720p.mp4").isCut)
        val all = listOf(legacy, Replacements.Done(2, "u2", "c2", 10, Replacements.CUT), Replacements.Done(3, "u3", "", 10, Replacements.VIDEO))
        // Nothing unchosen goes, and nothing whose copy cannot be read.
        assertEquals(listOf(1L), Replacements.confirmed(all, all.filter { it.original in setOf(1L, 3L) }.map { it.key }.toSet()) { it.copy.isNotBlank() }.map { it.original })
    }

    @Test
    fun recordsKeepCutDetails() {
        val json = org.json.JSONObject().put("5", org.json.JSONObject().put("uri", "u").put("copy", "c").put("saved", 9).put("kind", "cut").put("from", 1000).put("to", 25_000).put("dur", 190_000))
        val r = Replacements.parse(json).single()
        assertTrue(r.isCut)
        assertEquals("Cut 0:24 of 3:10", app.selects.mobile.ui.replacedKind(r))
    }

    // Bug 9: Recently cleared lists only what Selects trashed.

    @Test
    fun recentlyClearedIsOnlyWhatSelectsTrashed() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        ClearedLog.record(context, listOf("content://media/external/images/media/12", "content://media/external_primary/video/media/40"))
        val trash = listOf(
            ClearedItem(12, "content://media/external/images/media/12", "a", 1, 0, false),
            ClearedItem(13, "content://media/external/images/media/13", "b", 1, 0, false),
            ClearedItem(40, "content://media/external/video/media/40", "c", 1, 0, true),
            ClearedItem(12, "content://media/external/video/media/12", "d", 1, 0, true),
        )
        assertEquals(listOf("a", "c"), Cleared.ours(trash, ClearedLog.keys(context)).map { it.name })
        // Entries older than the trash keeps drop out.
        assertTrue(ClearedLog.prune(setOf("image:1|0"), 40 * day).isEmpty())
    }

    // Bug 11: reasons survive the cache.

    @Test
    fun cachedPilesKeepTheirReasons() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val p = listOf(photo(1), photo(2))
        CleanupCache.write(context, CleanupCache.Saved(listOf(CleanupGroup(Cleanup.SCREENSHOTS, null, p, mapOf(1L to "Screenshot, 94 days old"))), emptyList()))
        assertEquals("Screenshot, 94 days old", CleanupCache.read(context, p)!!.albums.single().why[1L])
    }
}
