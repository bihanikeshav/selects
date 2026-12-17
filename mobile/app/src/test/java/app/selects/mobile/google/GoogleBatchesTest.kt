package app.selects.mobile.google

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import app.selects.mobile.db.MediaEntry
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.AlbumSources
import app.selects.mobile.gallery.Folders
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.Verdict
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.SmartGroup
import app.selects.mobile.video.Video
import app.selects.mobile.TripFixture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GoogleBatchesTest {
    private val context = RuntimeEnvironment.getApplication()
    private val utc = ZoneOffset.UTC
    private val today = LocalDate.parse("2026-12-12")
    private val march = YearMonth.parse("2025-03")
    private val batch = GoogleBatches.Batch(1, march)

    private fun shot(id: Long, day: String, folder: String = "DCIM/Restored/") =
        TripFixture.photo(id, LocalDate.parse(day).atTime(10, 0).toInstant(utc).toEpochMilli() + id).copy(relativePath = folder, bytes = 1_000 + id)

    private fun trip(photos: List<Photo>) = SmartGroup("trip:${photos[0].id}", GroupKind.TRIP, photos, "", "")

    private fun waiting(photos: List<Photo>, trips: List<SmartGroup>, batch: GoogleBatches.Batch = this.batch, done: Set<YearMonth> = emptySet(), today: LocalDate = this.today) =
        GoogleBatches.waiting(batch, photos, trips, done, utc, today)

    // ---- What may be removed -------------------------------------------------------------------

    @Test
    fun onlyWhatCameDuringTheBatchIsPartOfIt() {
        val old = shot(1, "2025-03-10")
        val new = shot(2, "2025-03-10")
        val camera = shot(3, "2025-03-10", "DCIM/Camera/")
        val b = batch.copy(before = setOf(old.uri))
        assertEquals(listOf(new), GoogleBatches.members(b, listOf(old, new, camera)))
        assertTrue(GoogleBatches.restored("DCIM/Restored/") && GoogleBatches.restored("Pictures/restored"))
        assertFalse(GoogleBatches.restored("DCIM/Restored/Mine/") || GoogleBatches.restored("DCIM/Camera/"))
    }

    @Test
    fun theLastCheckRefusesEverythingItShould() {
        val photos = (1L..7L).map { shot(it, "2025-03-10") }
        val plan = GoogleBatches.Plan(keep = listOf(photos[5]), remove = photos, waiting = listOf(photos[6]))
        val present =
            mapOf(
                photos[0].uri to GoogleBatches.Seen("DCIM/Restored/", photos[0].bytes, 0),
                // Moved by the owner meanwhile.
                photos[1].uri to GoogleBatches.Seen("DCIM/Camera/", photos[1].bytes, 0),
                // Edited meanwhile: not the same file.
                photos[2].uri to GoogleBatches.Seen("DCIM/Restored/", 5L, 0),
                // photos[3] is gone already.
                photos[4].uri to GoogleBatches.Seen("DCIM/Restored/", photos[4].bytes, 0),
                photos[5].uri to GoogleBatches.Seen("DCIM/Restored/", photos[5].bytes, 0),
                photos[6].uri to GoogleBatches.Seen("DCIM/Restored/", photos[6].bytes, 0),
            )
        val b = batch.copy(before = setOf(photos[4].uri))
        assertEquals(listOf(photos[0]), GoogleBatches.removable(b, plan, present))
    }

    @Test
    fun theSortKeepsTheBestAndNeverDropsWhatItCouldNotJudge() {
        val best = shot(1, "2025-03-10")
        val fine = shot(2, "2025-03-10")
        val weak = shot(3, "2025-03-10")
        val unjudged = shot(4, "2025-03-10")
        val unread = shot(5, "2025-03-10").copy(status = "queued")
        val wait = shot(6, "2025-03-31")
        val mine = shot(7, "2025-03-10").copy(decision = "keep")
        val all = listOf(best, fine, weak, unjudged, unread, wait, mine)
        val v = mapOf(1L to Pile.BEST, 2L to Pile.KEPT, 3L to Pile.REJECTED, 5L to Pile.REJECTED, 6L to Pile.BEST, 7L to Pile.KEPT).mapValues { (id, pile) -> Verdict(all.first { it.id == id }, pile, "") }
        val strict = GoogleBatches.plan(batch, all, v, setOf(6))
        assertEquals(setOf(1L, 4L, 5L, 7L), strict.keep.map { it.id }.toSet())
        assertEquals(setOf(2L, 3L), strict.remove.map { it.id }.toSet())
        assertEquals(listOf(6L), strict.waiting.map { it.id })
        assertEquals(fine.bytes + weak.bytes, strict.freed)
        val wide = GoogleBatches.plan(batch.copy(onlyBest = false), all, v, setOf(6))
        assertEquals(listOf(3L), wide.remove.map { it.id })
        // The owner's word is final, also for a waiting photo.
        val chosen = GoogleBatches.plan(batch.copy(choices = mapOf(best.uri to false, weak.uri to true, wait.uri to true)), all, v, setOf(6))
        assertTrue(best in chosen.remove && weak in chosen.keep && wait in chosen.keep)
        // Only weak photos are ever listed for Google Photos itself.
        assertEquals(listOf("picked", "fine", "weak"), listOf(GoogleBatches.mark(best, v[1], true), GoogleBatches.mark(fine, v[2], false), GoogleBatches.mark(weak, v[3], false)))
    }

    // ---- Trips cut off at the edge --------------------------------------------------------------

    @Test
    fun aTripAtTheEndOfTheMonthWaitsAndOneInTheMiddleDoesNot() {
        val middle = listOf(shot(1, "2025-03-10"), shot(2, "2025-03-12"))
        val last = listOf(shot(3, "2025-03-27"), shot(4, "2025-03-30"))
        val first = listOf(shot(5, "2025-03-02"), shot(6, "2025-03-05"))
        val loose = listOf(shot(7, "2025-03-31"), shot(8, "2025-03-20"))
        val all = middle + last + first + loose
        val trips = listOf(trip(middle), trip(last), trip(first))
        assertEquals(setOf(3L, 4L, 5L, 6L, 7L), waiting(all, trips))
        // February is done: nothing can come before the trip of 2 March any more.
        assertEquals(setOf(3L, 4L, 7L), waiting(all, trips, done = setOf(YearMonth.parse("2025-02"))))
        assertTrue(waiting(all, trips, batch.copy(noWaiting = true)).isEmpty())
    }

    @Test
    fun aTripThatWaitedIsSortedWithTheNextBatch() {
        val carried = listOf(shot(1, "2025-03-27"), shot(2, "2025-03-30"))
        val more = listOf(shot(3, "2025-04-01"), shot(4, "2025-04-03"))
        val april = GoogleBatches.Batch(2, YearMonth.parse("2025-04"), carried = carried.map { it.uri }.toSet())
        val done = setOf(march)
        // It went on: one trip, whole now, sorted.
        assertTrue(waiting(carried + more, listOf(trip(carried + more)), april, done).isEmpty())
        // It did not: the old photos are sorted as they are, beside the new month.
        val other = listOf(shot(5, "2025-04-15"))
        assertTrue(waiting(carried + other, listOf(trip(carried)), april, done).isEmpty())
        assertTrue(waiting(carried, emptyList(), april, done).isEmpty())
    }

    @Test
    fun aVeryLongTripWaitsAgainWhileItGrows() {
        val carried = listOf(shot(1, "2025-03-27"))
        val month = listOf(shot(2, "2025-04-02"), shot(3, "2025-04-29"))
        val april = GoogleBatches.Batch(2, YearMonth.parse("2025-04"), carried = carried.map { it.uri }.toSet())
        assertEquals(setOf(1L, 2L, 3L), waiting(carried + month, listOf(trip(carried + month)), april, setOf(march)))
    }

    @Test
    fun theTripThePhoneIsOnNowDoesNotWaitForTheFuture() {
        val now = listOf(shot(1, "2026-12-08"), shot(2, "2026-12-11"))
        val december = GoogleBatches.Batch(1, YearMonth.parse("2026-12"))
        assertTrue(waiting(now, listOf(trip(now)), december).isEmpty())
        // Photos downloaded without naming a month: the photos themselves set the edges.
        val free = GoogleBatches.Batch(1, null)
        val photos = listOf(shot(3, "2025-03-01"), shot(4, "2025-03-15"), shot(5, "2025-03-28"))
        assertEquals(setOf(3L, 5L), waiting(photos, emptyList(), free))
    }

    @Test
    fun aPlaceIsSortedWholeAndNothingWaits() {
        val end = listOf(shot(1, "2025-03-27"), shot(2, "2025-03-30"))
        val germany = GoogleBatches.Batch(1, query = "Germany")
        assertTrue(waiting(end, listOf(trip(end)), germany).isEmpty())
        assertTrue(GoogleBatches.covered(germany).isEmpty())
        assertTrue(GoogleBatches.covered(GoogleBatches.Batch(1, query = "Germany 2025")).isEmpty())
        assertEquals(setOf(march), GoogleBatches.covered(batch.copy(query = "March 2025")))
        assertEquals(12, GoogleBatches.covered(GoogleBatches.Batch(1, query = "2025")).size)
    }

    @Test
    fun theSearchIsAPlaceATimeOrBoth() {
        assertEquals("Germany", GoogleBatches.query(" Germany ", null, null))
        assertEquals("Germany 2024", GoogleBatches.query("Germany", 2024, null))
        assertEquals("Munich March 2025", GoogleBatches.query("Munich", null, march))
        assertEquals("March 2025", GoogleBatches.query("", null, march))
        assertEquals(null, GoogleBatches.query("  ", null, null))
        assertTrue("Germany" in app.selects.mobile.ui.countriesLike("ger"))
        assertTrue(app.selects.mobile.ui.countriesLike("germany").isEmpty() && app.selects.mobile.ui.countriesLike("").isEmpty())
    }

    @Test
    fun videosGoUnlessTheOwnerKeepsThem() {
        fun video(id: Long, folder: String = "DCIM/Restored/") = Video(id, "content://media/external/video/media/$id", "v$id.mp4", 5_000 + id, 9_000, 1920, 1080, 1_741_600_000_000, "Restored", folder)
        val videos = listOf(video(1), video(2), video(3), video(4, "DCIM/Camera/"))
        val b = batch.copy(videos = true, before = setOf(videos[2].uri))
        val films = GoogleBatches.films(b, videos)
        // Not the one that was there before, nor the camera's; and none at all if older ones could not be told apart.
        assertEquals(listOf(-1L, -2L), films.map { it.id })
        assertTrue(GoogleBatches.films(b.copy(videos = false), videos).isEmpty())
        val plan = GoogleBatches.plan(b.copy(choices = mapOf(films[1].uri to true)), films, emptyMap(), emptySet())
        assertEquals(listOf(films[0]), plan.remove)
        assertEquals(listOf(films[1]), plan.keep)
        val present = videos.associate { it.uri to GoogleBatches.Seen(it.relativePath, it.bytes, it.modified) }
        assertEquals(listOf(films[0]), GoogleBatches.removable(b, plan, present))
    }

    // ---- On file --------------------------------------------------------------------------------

    @Test
    fun theBatchSurvivesARestart() {
        val b = GoogleBatches.Batch(9, march, setOf("a", "b"), setOf("c"), false, mapOf("d" to true, "e" to false), true, "March 2025", true)
        val saved = GoogleBatches.Saved(b, setOf("w"), setOf(march, march.plusMonths(1)))
        assertEquals(saved, GoogleBatches.decode(GoogleBatches.encode(saved)))
        val empty = GoogleBatches.Saved(null, setOf("w"), emptySet())
        assertEquals(empty, GoogleBatches.decode(GoogleBatches.encode(empty)))
        GoogleBatches.write(context, empty)
        assertEquals(setOf("w"), GoogleBatches.hidden(context))
        // The photos an open batch took on are back in the trips; the others go on waiting.
        GoogleBatches.write(context, saved)
        assertEquals(setOf("w"), GoogleBatches.hidden(context))
        GoogleBatches.write(context, GoogleBatches.Saved())
    }

    @Test
    fun theListRemembersEveryPhotoOnce() {
        val photos = listOf(shot(1, "2025-03-10"), shot(2, "2025-03-11"))
        val v = mapOf(2L to Verdict(photos[1], Pile.REJECTED, ""))
        GoogleBatches.ledger(context).delete()
        GoogleBatches.record(context, batch, photos.take(1), true, v)
        GoogleBatches.record(context, batch, photos.drop(1), false, v)
        assertEquals(mapOf("picked" to 1, "weak" to 1), GoogleBatches.marks(context))
        // Downloaded and sorted again, now kept.
        GoogleBatches.record(context, batch, photos.drop(1), true, v)
        assertEquals(mapOf("picked" to 2), GoogleBatches.marks(context))
    }

    @Test
    fun offersTheNextMonthBack() {
        assertEquals(YearMonth.parse("2026-11"), GoogleBatches.suggest(emptySet(), today))
        assertEquals(YearMonth.parse("2025-02"), GoogleBatches.suggest(setOf(march, march.plusMonths(1)), today))
        assertEquals(YearMonth.parse("2025-03"), GoogleBatches.suggest(setOf(march.plusMonths(1), march.minusMonths(4)), today))
    }

    @Test
    fun downloadedPhotosMakeTripsLikeCameraPhotos() {
        val restored = shot(1, "2025-03-10").copy(album = "Restored")
        val kept = shot(2, "2025-03-10", "DCIM/Selects/").copy(album = "Selects")
        val story = shot(3, "2025-03-10", "Pictures/Selects/").copy(album = "Selects")
        assertTrue(AlbumSources.camera(restored) && AlbumSources.camera(kept))
        assertFalse(AlbumSources.camera(story))
    }

    @Test
    fun theFoldersJoinTheAlbums() {
        fun entry(path: String, id: String) = MediaEntry("content://media/external/images/media/$id", "a.jpg", 1, path.trimEnd('/').substringAfterLast('/'), id, 1, 1, relativePath = path)
        val entries = listOf(entry("DCIM/Camera/", "1"), entry("DCIM/Restored/", "2"), entry("DCIM/Selects/", "3"))
        context.getSharedPreferences("google", 0).edit().clear().commit()
        GoogleBatches.write(context, GoogleBatches.Saved())
        assertEquals(setOf("1", "3"), GoogleBatches.track(context, entries, setOf("1")))
        // Turned off by the owner: it stays off.
        assertEquals(setOf("1"), GoogleBatches.track(context, entries, setOf("1")))
        // A batch needs Restored every time, even if it was turned off in between.
        GoogleBatches.write(context, GoogleBatches.Saved(batch))
        repeat(2) { assertEquals(setOf("1", "2"), GoogleBatches.track(context, entries, setOf("1"))) }
        GoogleBatches.write(context, GoogleBatches.Saved())
    }

    @Test
    fun anEditThatKeepsTheSizeIsNoticed() {
        val p = shot(1, "2025-03-10").copy(modified = 100)
        val plan = GoogleBatches.Plan(remove = listOf(p))
        assertEquals(listOf(p), GoogleBatches.removable(batch, plan, mapOf(p.uri to GoogleBatches.Seen("DCIM/Restored/", p.bytes, 100))))
        assertTrue(GoogleBatches.removable(batch, plan, mapOf(p.uri to GoogleBatches.Seen("DCIM/Restored/", p.bytes, 101))).isEmpty())
    }

    @Test
    fun aPlanMadeBeforeTheLastChoiceIsNotCarriedOut() {
        val ui = GoogleUi(GoogleBatches.Saved(batch), plan = GoogleBatches.Plan(), sorted = batch)
        assertTrue(ui.settled)
        assertFalse(ui.copy(saved = GoogleBatches.Saved(batch.copy(onlyBest = false))).settled)
        assertFalse(ui.copy(plan = null).settled)
    }

    @Test
    fun restoredIsReadDuringABatchWithoutChangingTheChosenFolders() {
        val entries = listOf(MediaEntry("content://media/external/images/media/1", "a.jpg", 1, "Restored", "2", 1, 1, relativePath = "DCIM/Restored/"))
        context.getSharedPreferences("google", 0).edit().clear().commit()
        Folders.setTracked(context, setOf("1"))
        GoogleBatches.write(context, GoogleBatches.Saved(batch))
        assertEquals(setOf("1", "2"), GoogleBatches.track(context, entries, setOf("1")))
        assertEquals(setOf("1", "2"), Folders.tracked(context))
        assertEquals(setOf("1"), Folders.chosen(context))
        GoogleBatches.write(context, GoogleBatches.Saved())
        assertEquals(setOf("1"), Folders.tracked(context))
    }

    @Test
    fun twoPhotosWithOneNameAndTimeAreTwoPhotos() {
        val a = shot(1, "2025-03-10").copy(name = "IMG_0001.jpg", taken = 5, bytes = 10)
        GoogleBatches.ledger(context).delete()
        GoogleBatches.record(context, batch, listOf(a, a.copy(id = 2, bytes = 11)), true, emptyMap())
        assertEquals(mapOf("picked" to 2), GoogleBatches.marks(context))
    }

    @Test
    fun theSearchLinkCarriesTheWordsWhole() {
        assertEquals("https://photos.google.com/search/Germany%20June%202024", GoogleBatches.searchLink("Germany June 2024").toString())
        assertEquals("Köln/Bonn 2023", GoogleBatches.searchLink("Köln/Bonn 2023").lastPathSegment)
    }
}
