package app.selects.mobile

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.captureToImage
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.foundation.layout.height
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.material.icons.outlined.AutoAwesomeMosaic
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import app.selects.mobile.faces.Face
import app.selects.mobile.faces.Person
import app.selects.mobile.ui.*
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import app.selects.mobile.work.Jobs
import app.selects.mobile.db.Photo
import app.selects.mobile.db.PhotoStore
import app.selects.mobile.gallery.FolderInfo
import app.selects.mobile.look.LookNote
import app.selects.mobile.cull.FaceSig
import app.selects.mobile.cull.PhotoRole
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.Stack
import app.selects.mobile.cull.TakeStacks
import app.selects.mobile.cull.TasteChange
import app.selects.mobile.cull.TasteOutcome
import app.selects.mobile.cull.TasteRound
import app.selects.mobile.cull.TripMoment
import app.selects.mobile.cull.Verdict
import app.selects.mobile.cleanup.Cleanup
import app.selects.mobile.cleanup.CleanupGroup
import app.selects.mobile.cleanup.ClearedItem
import app.selects.mobile.cleanup.Saved
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.JourneyNaming
import app.selects.mobile.trips.OfflinePlaces
import app.selects.mobile.trips.SmartGroup
import app.selects.mobile.trips.SmartGrouping
import app.selects.mobile.trips.TripSpan
import app.selects.mobile.trips.WorldMap
import app.selects.mobile.story.InstaFormat
import app.selects.mobile.story.ShareSets
import app.selects.mobile.story.StoryAlternatives
import app.selects.mobile.story.StoryBudget
import app.selects.mobile.story.StoryPicker
import app.selects.mobile.video.Replacements
import app.selects.mobile.video.Video
import app.selects.mobile.google.GoogleBatches
import app.selects.mobile.google.GoogleUi
import app.selects.mobile.update.Release
import app.selects.mobile.update.UpdateState
import app.selects.mobile.library.Album
import app.selects.mobile.library.IsThisAnswers
import app.selects.mobile.library.IsThisPerson
import app.selects.mobile.library.PersonCard
import app.selects.mobile.library.Space
import app.selects.mobile.library.StrayCard
import app.selects.mobile.library.TripCull
import app.selects.mobile.library.UiState

/**
 * Renders the main screens with real photos to PNG files, so the design can be checked without a
 * phone. Skipped unless SELECTS_SHOTS points to a folder of sample JPEGs.
 * Output: build/screens/<name>.png (or SELECTS_SHOTS_OUT).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val samples = System.getenv("SELECTS_SHOTS")?.let(::File)
    private val out = File(System.getenv("SELECTS_SHOTS_OUT") ?: "build/screens").apply { mkdirs() }
    private val insets = PaddingValues(top = 36.dp, bottom = 80.dp)
    private val bitmaps = HashMap<String, androidx.compose.ui.graphics.ImageBitmap>()

    /** The thumbnail cache is small; a screen's own photos go back in just before it renders. */
    private fun reprime(photos: List<Photo>) = photos.forEach { p -> bitmaps[p.uri]?.let { Images.prime(p, it) } }

    private fun photos(prefix: String, start: LocalDateTime, places: List<Pair<Double, Double>>): List<Photo> {
        val files = samples!!.listFiles { f -> f.name.startsWith(prefix) && f.name.endsWith(".jpg") }!!.sortedBy { it.name }
        return files.mapIndexed { i, f ->
            val bitmap = BitmapFactory.decodeFile(f.path)
            val photo =
                Photo(
                    id = (prefix.hashCode().toLong() and 0xffff) * 1000 + i,
                    uri = "content://test/${f.name}",
                    name = f.name,
                    status = "ready",
                    preview = null,
                    score = 70,
                    reason = null,
                    decision = "unreviewed",
                    error = null,
                    taken = start.plusHours(i * 7L).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                    album = "Camera",
                    albumId = "camera",
                    bytes = 3_000_000,
                    latitude = places[i % places.size].first,
                    longitude = places[i % places.size].second,
                    source = "gallery",
                    aspect = bitmap.width.toDouble() / bitmap.height,
                )
            Images.prime(photo, bitmap.asImageBitmap())
            bitmaps[photo.uri] = bitmap.asImageBitmap()
            if (i == 0) println("SHOTDEBUG ${f.name} ${bitmap.width}x${bitmap.height} px=${Integer.toHexString(bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))} cached=${Images.cached(photo, 384) != null}")
            photo
        }
    }

    private fun album(key: String, title: String, dates: String, photos: List<Photo>): Album {
        val group = SmartGroup("trip:$key", GroupKind.TRIP, photos, dates, dates, title)
        return Album(group, title, "$dates, ${photos.size} photos", dates, photos.take(4), 2025, false)
    }

    private fun cull(photos: List<Photo>): TripCull =
        TripCull(
            photos.mapIndexed { i, p ->
                when (i % 5) {
                    0, 3 -> Verdict(p, Pile.BEST, "One of the best of this trip")
                    1 -> Verdict(p, Pile.REVIEW, listOf("Blurred. May be motion blur.", "Nearly one of the best", "Hard to judge")[i % 3])
                    4 -> Verdict(p, Pile.REJECTED, "Very blurry")
                    else -> Verdict(p, Pile.KEPT, "Kept")
                }
            }
        )

    private fun shot(name: String, content: @Composable () -> Unit) {
        // Looping animations never let the UI go idle; drive the clock by hand instead.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SelectsTheme {
                androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) { content() }
            }
        }
        repeat(20) { compose.mainClock.advanceTimeBy(100) }
        compose.mainClock.advanceTimeBy(16)
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bitmap))
        File(out, "$name.png").also { it.parentFile?.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun fixture(): UiState {
        assumeTrue(samples?.isDirectory == true)
        val egypt = photos("egypt", LocalDateTime.of(2025, 3, 16, 9, 0), listOf(30.0 to 31.2, 25.7 to 32.6, 31.2 to 29.9))
        val jordan = photos("jordan", LocalDateTime.of(2025, 3, 27, 9, 0), listOf(30.3 to 35.4, 29.6 to 35.4))
        val ladakh = photos("ladakh", LocalDateTime.of(2026, 3, 30, 9, 0), listOf(34.1 to 77.6, 34.2 to 77.4))
        val albums = listOf(album("ladakh", "Ladakh", "30 Mar - 5 Apr 2026", ladakh), album("egypt", "Egypt", "16 - 26 Mar 2025", egypt), album("jordan", "Jordan", "27 Mar - 1 Apr 2025", jordan))
        val people =
            listOf(ladakh[2], ladakh[3], egypt[0], jordan[1]).mapIndexed { i, p ->
                PersonCard(Person(i + 1L, if (i == 0) "You" else "P${i + 1}", i == 0, i + 1, i == 0, false, i + 1L, 40 - i * 8, 30 - i * 6), p, Face(i + 1L, p.id, 0.35f, 0.15f, 0.3f, 0.3f, 0.9f, 120, 0f, 0.1f, 0f, i + 1L))
            }
        return UiState(loaded = true, hasAccess = true, fullAccess = true, locationAccess = true, albums = albums, culls = albums.associate { it.key to cull(it.photos) }, people = people, meId = 1L, meConfirmed = false, cleanupReady = true)
    }

    @Test
    fun trips() {
        val state = fixture()
        shot("trips") { AlbumsScreen(state, insets, {}, {}, {}, {}, {}, {}) }
    }

    @Test
    fun trip() {
        val state = fixture()
        val egypt = state.albums.first { it.title == "Egypt" }
        shot("trip") { TripScreen(egypt, state.culls[egypt.key], insets, { "Luxor" }, {}, { _, _ -> }, {}, {}, {}, {}) }
    }

    /** A trip of several days with photos taken on the way there. */
    @Test
    fun tripWithPhotosOnTheWay() {
        val state = fixture()
        val egypt = state.albums.first { it.title == "Egypt" }
        val album = egypt.copy(group = egypt.group.copy(onTheWay = state.albums.first { it.title != "Egypt" }.photos.take(2)))
        compose.setContent { SelectsTheme { TripScreen(album, state.culls[egypt.key], insets, { "Luxor" }, {}, { _, _ -> }, {}, {}, {}, {}) } }
        compose.onAllNodes(androidx.compose.ui.test.hasScrollToNodeAction())[0].performScrollToNode(androidx.compose.ui.test.hasText("On the way"))
        compose.onNodeWithText("On the way").assertExists()
    }

    @Test
    fun story() {
        val state = fixture()
        val egypt = state.albums.first { it.title == "Egypt" }
        shot("story") { StoryScreen(egypt, state.culls[egypt.key], insets, { "Luxor" }, {}) { _, _ -> } }
    }

    @Test
    fun people() {
        val state = fixture()
        shot("people") { PeopleScreen(state, insets, null, {}, {}) }
    }
    private fun cleanupState(): UiState {
        val state = fixture()
        val p = state.albums.flatMap { it.photos }
        val groups =
            listOf(
                CleanupGroup(Cleanup.SIMILAR, p[0], p.subList(1, 4)),
                CleanupGroup(Cleanup.SIMILAR, p[5], p.subList(6, 8)),
                CleanupGroup(Cleanup.EXACT, p[9], listOf(p[10])),
                CleanupGroup(Cleanup.SCREENSHOTS, null, p.subList(11, 15)),
                CleanupGroup(Cleanup.LOW_DETAIL, null, p.subList(15, 18)),
                CleanupGroup(Cleanup.RESAVED, p[18], listOf(p[19])),
            )
        return state.copy(albumCleanup = groups, freedBytes = 1_200_000_000)
    }

    @Test
    fun cleanup() {
        val state = cleanupState()
        shot("cleanup") { CleanupScreen(state, insets, {}, {}, {}, openKind = { _, _ -> }) }
    }

    private fun spaceState(): UiState {
        val state = cleanupState()
        val p = state.albums.flatMap { it.photos }
        val videos = (1L..6L).map { Video(9000 + it, p[it.toInt()].uri, "VID_$it.mp4", (400L + it * 90) * 1024 * 1024, (40L + it * 30) * 1000, 3840, 2160, p[it.toInt()].taken, "Camera", "DCIM/Camera/") }
        val cleared = p.take(5).mapIndexed { i, x -> ClearedItem(x.id, x.uri, x.name, 3_000_000, System.currentTimeMillis() + (i * 5 + 3) * 86_400_000L, false) }
        return state.copy(
            space = Space(loaded = true, bigVideos = videos, longVideos = videos.take(3), rawCopies = p.subList(20, 23), oldRaws = p.subList(23, 30), replaced = listOf(Replacements.Done(1, "", "", 900_000_000, Replacements.VIDEO)), cleared = cleared),
            storyPiles = listOf(CleanupGroup(StoryBudget.kind("k", "Nepal"), null, p.subList(30, 40))),
        )
    }

    @Test
    fun cleanupSpace() {
        val state = spaceState()
        shot("cleanup-space") { CleanupScreen(state, insets, {}, {}, {}, openKind = { _, _ -> }) }
    }

    @Test
    fun bigVideos() {
        shot("big-videos") { app.selects.mobile.ui.BigVideosScreen(spaceState().space.bigVideos, insets, {}, shrink = { _, _ -> }) }
    }

    @Test
    fun oldRaws() {
        shot("old-raws") { app.selects.mobile.ui.RawScreen(false, spaceState().space.oldRaws, insets, {}, { _, _ -> }, act = {}) }
    }

    @Test
    fun recentlyCleared() {
        shot("cleared") { app.selects.mobile.ui.ClearedScreen(spaceState().space.cleared, insets, {}, {}, {}) }
    }

    @Test
    fun beyondTheStory() {
        val state = spaceState()
        shot("beyond-story") { CleanKindScreen(state.storyPiles.first().kind, state.storyPiles, insets, {}, { _, _ -> }, {}) }
    }

    @Test
    fun cleanupBursts() {
        val state = cleanupState()
        shot("cleanup-bursts") { CleanKindScreen(Cleanup.SIMILAR, state.albumCleanup, insets, {}, { _, _ -> }, {}) }
    }

    @Test
    fun cleanupScreenshots() {
        val state = cleanupState()
        shot("cleanup-grid") { CleanKindScreen(Cleanup.SCREENSHOTS, state.albumCleanup, insets, {}, { _, _ -> }, {}) }
    }

    // ---- Selection: Best with reasons, close calls, coverage, burst choice ----------------------

    private val selectionPlaces = listOf("Leh", "Nubra", "Pangong", "Hanle")

    private fun selectionPlace(p: Photo, all: List<Photo>): String = selectionPlaces[(all.indexOf(p) / 2).coerceAtLeast(0) % selectionPlaces.size]

    /** A Ladakh trip as culling would leave it: picks with reasons, runners-up, moments with two gaps. */
    private fun selectionTrip(): Pair<Album, TripCull> {
        assumeTrue(samples?.isDirectory == true)
        // One prefix only: the thumbnail cache holds about 14 primed samples at 360 px.
        val photos = photos("ladakh", LocalDateTime.of(2026, 3, 30, 9, 0), listOf(34.1 to 77.6, 34.2 to 77.4))
        val all = photos.sortedBy { it.taken }
        val roles = listOf(PhotoRole.OWNER, PhotoRole.SCENE, PhotoRole.OWNER_GROUP, PhotoRole.SCENE, PhotoRole.GROUP)
        val highlights = listOf("best light of the day", "best of this spot", "your pick of 4 takes", "sharpest of the day", "one of the trip's best")
        val misses = listOf("A sharper take of this exists", "Already 2 picks from this spot", "Low light", "Similar to pick #3")
        var b = 0
        var c = 0
        val verdicts =
            all.mapIndexed { i, p ->
                when {
                    i % 3 == 0 && b < 5 -> Verdict(p, Pile.BEST, "One of the best of this trip", role = roles[b], highlight = highlights[b], yours = b == 2).also { b++ }
                    i % 3 == 1 && c < 4 -> Verdict(p, Pile.KEPT, "Kept", role = PhotoRole.SCENE, missed = misses[c], closeCall = true).also { c++ }
                    i % 3 == 2 && i > 9 -> Verdict(p, Pile.REVIEW, "Nearly one of the best", missed = "Just below the limit for Best")
                    else -> Verdict(p, Pile.KEPT, "Kept", missed = "Just below the limit for Best")
                }
            }
        val zone = ZoneId.systemDefault()
        val byDay = all.groupBy { java.time.Instant.ofEpochMilli(it.taken).atZone(zone).toLocalDate().toEpochDay() to selectionPlace(it, all) }
        val best = verdicts.filter { it.pile == Pile.BEST }.map { it.photo.id }.toSet()
        val moments =
            byDay.entries.map { (key, list) ->
                TripMoment(key.first, key.second, list.map { it.id }, list.filter { it.id in best }.map { it.id }, list.filter { it.id !in best }.take(4).map { it.id })
            }
        val stack = Stack(all.subList(1, 4), all[3], mapOf(all[1].id to listOf("Sharpest"), all[3].id to listOf("Eyes open")), suggested = all[1], chosenByYou = true)
        val group = SmartGroup("trip:ladakh-sel", GroupKind.TRIP, all, "30 Mar - 5 Apr 2026", "30 Mar - 5 Apr 2026", "Ladakh")
        val album = Album(group, "Ladakh", "30 Mar - 5 Apr 2026, ${all.size} photos", "30 Mar - 5 Apr 2026", all.take(4), 2026, false)
        return album to TripCull(verdicts, stacks = listOf(stack), moments = moments)
    }

    @Test
    @Config(qualifiers = "w411dp-h1500dp-xxhdpi")
    fun selectionTripCloseCalls() {
        val (album, cull) = selectionTrip()
        val all = album.photos
        shot("selection-trip") { TripScreen(album, cull, insets, { selectionPlace(it, all) }, {}, { _, _ -> }, {}, {}, {}, {}) }
    }

    @Test
    @Config(qualifiers = "w411dp-h1500dp-xxhdpi")
    fun selectionCoverageGap() {
        val (album, cull) = selectionTrip()
        val all = album.photos
        val gap = cull.moments.indexOfFirst { it.best.isEmpty() }
        assumeTrue(gap >= 0)
        shot("selection-coverage-gap") { TripScreen(album, cull, insets, { selectionPlace(it, all) }, {}, { _, _ -> }, {}, {}, {}, {}, openMoment = gap) }
    }

    @Test
    fun selectionBurstChosen() {
        val (album, cull) = selectionTrip()
        shot("selection-burst-chosen") { BurstScreen(album, cull.stacks, 0, insets, {}, { _, _ -> }, {}) }
    }

    @Test
    fun selectionBestReason() {
        val (album, cull) = selectionTrip()
        val all = album.photos
        shot("selection-best-reason") { TripScreen(album, cull, insets, { selectionPlace(it, all) }, {}, { _, _ -> }, {}, {}, {}, {}, peek = cull.best.first().photo.id) }
    }

    // Keep-first Clean up (Dec 2026): what the owner sees before anything goes.

    private fun keepFirstState(): UiState {
        val state = fixture()
        val p = state.albums.flatMap { it.photos }
        // Safe with any number of samples: photos are reused cyclically (with fresh ids) past the end.
        fun at(i: Int) = p.cyc(i)
        // Four real bursts (seconds apart), retimed so the reasons read true.
        fun burst(from: Int, start: Long, best: Int = -1) =
            (0 until 4).map { k -> at(from + k).copy(taken = start + k * 2_000L + k * 900L, detail = if (k == 0) 0.02 else 0.012 - k * 0.002, burstBest = k == best, score = 80 - k * 6) }
        val b1 = burst(0, 1_743_400_000_000L, best = 0)
        val b2 = burst(4, 1_743_500_000_000L)
        val b3 = burst(8, 1_743_600_000_000L)
        val sets = listOf(b1, b2, b3).map { b -> CleanupGroup(Cleanup.SIMILAR, b[0], b.drop(1), b.drop(1).associate { it.id to Cleanup.retakeWhy(b[0], it) }) }
        val now = System.currentTimeMillis()
        val soft = (16 until 22).map { at(it) }.mapIndexed { i, x -> x.copy(detail = 0.00003 + i * 0.00001) }
        val shots = (22 until 28).map { at(it) }.mapIndexed { i, x -> x.copy(taken = now - (40L + i * 27) * 86_400_000L) }
        // Byte-identical copies: the same picture under another uri, in another folder.
        fun copyOf(x: Photo, album: String) = x.copy(id = x.id + 500, uri = x.uri + "-copy", album = album).also { c -> bitmaps[x.uri]?.let { bitmaps[c.uri] = it } }
        val wa = copyOf(at(28), "WhatsApp Images")
        val dl = copyOf(at(30), "Download")
        val exact = CleanupGroup(Cleanup.EXACT, at(28), listOf(wa), mapOf(wa.id to "Identical file to the one in Camera"))
        val groups =
            sets + exact +
                CleanupGroup(Cleanup.EXACT, at(30), listOf(dl), mapOf(dl.id to "Identical file to the one in Camera")) +
                CleanupGroup(Cleanup.LOW_DETAIL, null, soft, soft.associate { it.id to Cleanup.lowDetailWhy(it.detail!!, 0.0011) }) +
                CleanupGroup(Cleanup.SCREENSHOTS, null, shots, shots.associate { it.id to "Screenshot, %,d days old".format((now - it.taken) / 86_400_000L) }) +
                CleanupGroup(Cleanup.RESAVED, at(32), listOf(at(33).copy(album = "WhatsApp Images")), mapOf(at(33).id to "Also in Camera · 3 months later"))
        val replaced =
            listOf(
                Replacements.Done(at(34).id, at(34).uri, "c1", 2_400_000_000, Replacements.VIDEO, originalBytes = 3_100_000_000, copyBytes = 700_000_000, durationMs = 412_000),
                Replacements.Done(at(35).id, at(35).uri, "c2", 1_650_000_000, Replacements.CUT, originalBytes = 1_720_000_000, copyBytes = 70_000_000, fromMs = 62_000, toMs = 86_000, durationMs = 190_000),
                Replacements.Done(at(36).id, at(36).uri, "c3", 860_000_000, Replacements.VIDEO, originalBytes = 1_180_000_000, copyBytes = 320_000_000, durationMs = 151_000),
                Replacements.Done(at(37).id, at(37).uri, "c4", 21_000_000, Replacements.RAW, originalBytes = 27_000_000, copyBytes = 6_000_000),
            )
        return state.copy(
            albumCleanup = groups,
            freedBytes = 640_000_000,
            totals = Saved.Totals(3_900_000_000, 812),
            space = Space(loaded = true, replaced = replaced, protectedPhotos = (38 until 46).map { at(it) }),
        )
    }

    @Test
    fun keepFirstHome() {
        val state = keepFirstState()
        reprime(piles(state.albumCleanup).flatMap { it.photos.take(3) })
        shot("01-home") { CleanupScreen(state, insets, {}, {}, {}, openKind = { _, _ -> }) }
    }

    @Test
    fun keepFirstRetakes() {
        val state = keepFirstState()
        val sets = state.albumCleanup.filter { it.kind == Cleanup.SIMILAR }
        // The first set confirmed ("Keep this, clear 3 others").
        val confirmed = sets[0].candidates.map { it.id }.toSet()
        val eyes = mapOf(sets[0].keeper!!.id to PhotoSignals(faces = 2, eyesClosed = 0), sets[0].candidates[0].id to PhotoSignals(faces = 2, eyesClosed = 1))
        reprime(sets.flatMap { listOfNotNull(it.keeper) + it.candidates })
        shot("02b-retakes-confirmed") {
            CleanKindScreen(Cleanup.SIMILAR, state.albumCleanup, insets, {}, { _, _ -> }, {}, signals = { eyes[it] }, preselected = confirmed)
        }
    }

    @Test
    fun keepFirstRetakesToConfirm() {
        val state = keepFirstState()
        val sets = state.albumCleanup.filter { it.kind == Cleanup.SIMILAR }
        val eyes = mapOf(sets[0].keeper!!.id to PhotoSignals(faces = 2, eyesClosed = 0), sets[0].candidates[0].id to PhotoSignals(faces = 2, eyesClosed = 1))
        reprime(sets.flatMap { listOfNotNull(it.keeper) + it.candidates })
        shot("02a-retakes-to-confirm") {
            CleanKindScreen(Cleanup.SIMILAR, state.albumCleanup, insets, {}, { _, _ -> }, {}, signals = { eyes[it] })
        }
    }

    @Test
    fun keepFirstReasonsAndBadges() {
        val state = keepFirstState()
        val soft = state.albumCleanup.single { it.kind == Cleanup.LOW_DETAIL }.candidates
        reprime(soft)
        shot("03-pile-reasons-badges") {
            CleanKindScreen(Cleanup.LOW_DETAIL, state.albumCleanup, insets, {}, { _, _ -> }, {}, preselected = soft.take(3).map { it.id }.toSet())
        }
    }

    @Test
    fun keepFirstExactCopies() {
        val state = keepFirstState()
        reprime(state.albumCleanup.filter { it.kind == Cleanup.EXACT }.flatMap { listOfNotNull(it.keeper) + it.candidates })
        shot("04-exact-copies") { CleanKindScreen(Cleanup.EXACT, state.albumCleanup, insets, {}, { _, _ -> }, {}) }
    }

    @Test
    fun keepFirstRegretCheck() {
        val state = keepFirstState()
        val going = state.albumCleanup.flatMap { it.candidates }.distinctBy { it.id }.mapIndexed { i, p -> p.copy(score = 40 + (i * 37) % 50, bytes = 11_000_000) }
        val picks = Cleanup.regretPicks(going, 6)
        reprime(picks)
        val cleared = going.map { it.id }.toSet() - picks[1].id
        shot("05-regret-check") {
            androidx.compose.foundation.layout.Box(
                androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF060607)).padding(top = 120.dp)
            ) {
                androidx.compose.material3.Surface(
                    color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                    modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                ) {
                    androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(top = 28.dp)) {
                        RegretCheck(going, going.size, picks, cleared, {}, { _, _ -> }, {}, {})
                    }
                }
            }
        }
    }

    @Test
    fun keepFirstFreeItReview() {
        val state = keepFirstState()
        reprime(state.albums.flatMap { it.photos }.let { all -> (34 until 38).map { all.cyc(it) } })
        shot("06-free-it-review") { ReplacedScreen(state.space.replaced, insets, {}) {} }
    }

    @Test
    fun keepFirstProtected() {
        val state = keepFirstState()
        reprime(state.space.protectedPhotos)
        shot("07-protected") { ProtectedScreen(state.space.protectedPhotos, insets, {}, { _, _ -> }) {} }
    }

    // ---- Wave 2: teach your taste, share sets -----------------------------------------------

    /** The Ladakh selection trip with faces: the owner (1) and two friends (2, 3) in the people shots. */
    private fun shareTrip(): Triple<Album, TripCull, List<PersonCard>> {
        val (album, cull) = selectionTrip()
        val all = album.photos
        fun f(id: Long, me: Boolean, x: Float) = FaceSig(id, me, x, 0.3f, 0.14f, 0.2f, 0.05f, 200)
        val signals =
            all.mapIndexed { i, p ->
                p.id to
                    when (i % 4) {
                        0 -> PhotoSignals(faces = 1, hasMe = true, people = listOf(1L), faceList = listOf(f(1, true, 0.42f)))
                        1 -> PhotoSignals(faces = 2, hasMe = true, people = listOf(1L, 2L), faceList = listOf(f(1, true, 0.3f), f(2, false, 0.6f)))
                        2 -> PhotoSignals(faces = 2, hasMe = false, people = listOf(2L, 3L), faceList = listOf(f(2, false, 0.25f), f(3, false, 0.62f)))
                        else -> PhotoSignals(tags = mapOf("landscape" to 0.9f))
                    }
            }.toMap()
        val people =
            listOf(1L to "You", 2L to "Tsering", 3L to "P3").mapIndexed { i, (id, name) ->
                val cover = all[(i * 4 + 1).coerceAtMost(all.size - 1)]
                PersonCard(Person(id, name, id != 3L, id.toInt(), id == 1L, false, id, 40 - i * 8, 30 - i * 6), cover, Face(id, cover.id, 0.3f + 0.3f * (i % 2), 0.25f, 0.18f, 0.25f, 0.9f, 120, 0f, 0.1f, 0f, id))
            }
        return Triple(album, cull.copy(signals = signals), people)
    }

    @Test
    @Config(qualifiers = "w411dp-h1500dp-xxhdpi")
    fun wave2TripEntries() {
        val (album, cull) = selectionTrip()
        val all = album.photos
        reprime(all)
        shot("wave2-trip-entries") {
            TripScreen(album, cull, insets, { selectionPlace(it, all) }, {}, { _, _ -> }, {}, {}, {}, {}, teach = {}, carousel = {}, friends = {})
        }
    }

    @Test
    fun wave2TastePair() {
        val (album, _) = selectionTrip()
        val all = album.photos
        reprime(all.take(6))
        shot("wave2-taste-pair") { TasteRoundScreen(TasteRound(album.key, all.take(6)), setOf(all[1].id, all[4].id), 2, 8, insets, {}, {}, {}, {}) }
    }

    @Test
    fun wave2TasteDone() {
        val (album, _) = selectionTrip()
        val all = album.photos
        reprime(all.take(6))
        shot("wave2-taste-done") { TasteDoneScreen(TasteOutcome(listOf(TasteChange("Rome", all.take(3), all.subList(3, 6)), TasteChange("Ladakh", all.take(1), all.subList(1, 2))), 64, 0.18, app.selects.mobile.ml.LearnedTaste.Proof(51, 64)), insets, {}, {}, {}) }
    }

    @Test
    @Config(qualifiers = "w411dp-h1100dp-xxhdpi")
    fun wave2Carousel() {
        val (album, cull, _) = shareTrip()
        reprime(album.photos)
        shot("wave2-carousel") { CarouselScreen(album, cull, insets, { selectionPlace(it, album.photos) }, {}) }
    }

    @Test
    fun wave2FriendBundles() {
        val (album, cull, people) = shareTrip()
        val bundles = ShareSets.friends(cull, people, 1L)
        reprime(album.photos)
        shot("wave2-friend-bundles") { FriendBundlesScreen(album, bundles, insets, {}) {} }
    }

    @Test
    fun wave2FriendBundle() {
        val (_, cull, people) = shareTrip()
        val bundle = ShareSets.friends(cull, people, 1L).first()
        reprime(bundle.photos)
        shot("wave2-friend-bundle") { FriendBundleScreen(bundle, insets, {}) }
    }

    // ---- Journeys: trips back to back, as one card on Trips and one screen of chapters ----------

    private fun journeyState(): UiState {
        val base = fixture()
        val (ladakh, egypt, jordan) = base.albums
        val photos = (egypt.photos + jordan.photos).sortedBy { it.taken }
        val group = SmartGroup("journey:2025-03-16", GroupKind.JOURNEY, photos, "Mar–Apr ’25", "Mar–Apr ’25", "Middle East", listOf(egypt.key, jordan.key), "2 countries")
        val journey = Album(group, "Middle East", "Mar–Apr ’25 · 2 countries", "Mar–Apr ’25 · 2 countries · ${photos.size} photos", photos.take(4), 2025, false)
        val older = album("gokarna", "Gokarna", "26–28 Jul ’24", ladakh.photos.takeLast(5))
        val albums = listOf(ladakh, journey, egypt, jordan, older)
        return base.copy(albums = albums, culls = albums.associate { it.key to cull(it.photos) })
    }

    private fun journeyHome(name: String, scrollDp: Float = 0f) {
        val state = journeyState()
        // Only what the list shows: each card's first Best photo, and row thumbnails.
        reprime(state.albums.mapNotNull { state.culls[it.key]?.covers?.firstOrNull() } + state.albums.flatMap { it.covers.take(1) })
        shellShot(name, 0, scrollDp) { pad -> AlbumsScreen(state, pad, {}, {}, {}, {}, {}, {}) }
    }

    private fun mapShot(name: String) {
        val state = journeyState()
        reprime(state.albums.mapNotNull { state.culls[it.key]?.covers?.firstOrNull() })
        val map = WorldMap.read(java.util.zip.GZIPInputStream(File("src/main/assets/map.bin").inputStream()))
        shellShot(name, 0) { pad -> AlbumsScreen(state, pad, {}, {}, {}, {}, {}, {}, startOnMap = true, worldMap = map) }
    }

    @Test fun mapLight() = mapShot("map-light")

    private fun foldedShot(name: String) {
        val state = journeyState()
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        AppSettings.setFoldedJourneys(context, setOf("journey:2025-03-16"))
        reprime(state.albums.mapNotNull { state.culls[it.key]?.covers?.firstOrNull() } + state.albums.flatMap { it.covers.take(1) })
        shellShot(name, 0) { pad -> AlbumsScreen(state, pad, {}, {}, {}, {}, {}, {}) }
    }

    /** A journey folding up, held still along the way. */
    private fun foldFrame(percent: Int) {
        val state = journeyState()
        val journey = state.albums.first { it.group.kind == GroupKind.JOURNEY }
        val cities = journey.group.chapters.mapNotNull { key -> state.albums.firstOrNull { it.key == key } }.map { it to app.selects.mobile.ui.glance(it, state) }
        reprime(cities.mapNotNull { (city, g) -> g.picks.firstOrNull() ?: city.covers.firstOrNull() })
        shot("fold-$percent") { app.selects.mobile.ui.JourneyFold(journey, cities, app.selects.mobile.ui.journeyCovers(cities), open = true, {}, {}, at = percent / 100f) }
    }

    /** A fold of ten cities, a picture at each tenth of its time. */
    @Test
    fun longFold() {
        val state = journeyState()
        val journey = state.albums.first { it.group.kind == GroupKind.JOURNEY }
        val photos = state.albums.flatMap { it.photos }.distinctBy { it.id }
        val base = state.albums.first { it.group.kind == GroupKind.TRIP }
        val cities = (0 until 10).map { i -> base.copy(title = "City ${i + 1}", covers = listOf(photos[i * 2 % photos.size])) to app.selects.mobile.ui.glance(base, state.copy(culls = emptyMap())) }
        reprime(cities.flatMap { it.first.covers })
        val at = androidx.compose.runtime.mutableFloatStateOf(1f)
        shot("longfold-0") {
            androidx.compose.foundation.layout.Column {
                app.selects.mobile.ui.JourneyFold(journey, cities, listOf(cities[0], cities[6], cities[2]).map { it.first.covers.first() }, open = true, {}, {}, at = at.floatValue)
                // Stands for the trip below.
                androidx.compose.material3.Surface(color = androidx.compose.ui.graphics.Color.Gray, modifier = androidx.compose.ui.Modifier.fillMaxWidth().height(500.dp)) {}
            }
        }
        for (k in 1..10) {
            at.floatValue = app.selects.mobile.ui.FoldMath.folding(k / 10f, 10)
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            repeat(5) { compose.mainClock.advanceTimeBy(100) }
            compose.waitForIdle()
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            File(out, "longfold-$k.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun fold0() = foldFrame(0)
    @Test fun fold15() = foldFrame(15)
    @Test fun fold30() = foldFrame(30)
    @Test fun fold50() = foldFrame(50)
    @Test fun fold70() = foldFrame(70)
    @Test fun fold100() = foldFrame(100)

    @Test fun foldedLight() = foldedShot("folded-light")

    @Test @Config(qualifiers = "+night") fun foldedDark() = foldedShot("folded-dark")

    @Test @Config(qualifiers = "+night") fun mapDark() = mapShot("map-dark")

    /** The owner's own trips, without their photos: checks the list and the map at real size. Needs SELECTS_DB. */
    private fun realTrips(): UiState {
        val source = System.getenv("SELECTS_DB")?.let(::File)
        assumeTrue(source?.isFile == true)
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        context.deleteDatabase("selects.db")
        source!!.copyTo(context.getDatabasePath("selects.db").apply { parentFile?.mkdirs() }, overwrite = true)
        val places = java.util.zip.GZIPInputStream(File("src/main/assets/places.bin").inputStream()).use(OfflinePlaces::read)
        val photos = PhotoStore(context).use { it.catalog() }.filter { it.source == "gallery" && it.album == "Camera" }
        val plan = SmartGrouping.plan(photos, ZoneId.of("Asia/Kolkata"), { a, b -> places.lookup(a, b)?.place?.country }, emptyList(), { a, b -> places.lookup(a, b)?.place?.name })
        val byKey = plan.groups.associateBy { it.key }
        val albums =
            plan.groups.map { g ->
                val named = if (g.kind != GroupKind.JOURNEY) g else g.copy(place = JourneyNaming.title(g.chapters.mapNotNull(byKey::get).map { JourneyNaming.stop(it) { a, b -> places.lookup(a, b)?.place } }, plan.homeCountries))
                val title = named.place ?: named.title
                val year = java.time.Instant.ofEpochMilli(g.end).atZone(ZoneId.of("Asia/Kolkata")).year
                Album(named, title, listOfNotNull(g.dateLabel, g.stops).joinToString(" · "), "", g.photos.take(1), year, false)
            }
        return UiState(loaded = true, hasAccess = true, fullAccess = true, locationAccess = true, albums = albums)
    }

    private fun realShot(name: String, map: Boolean, scrollDp: Float = 0f) {
        val state = realTrips()
        val world = WorldMap.read(java.util.zip.GZIPInputStream(File("src/main/assets/map.bin").inputStream()))
        shellShot(name, 0, scrollDp) { pad -> AlbumsScreen(state, pad, {}, {}, {}, {}, {}, {}, startOnMap = map, worldMap = world) }
    }

    @Test @Config(qualifiers = "+night") fun realMapDark() = realShot("real-map-dark", true)

    @Test @Config(qualifiers = "+night") fun realListDark() = realShot("real-list-dark", false)

    @Test fun realListLightDeep() = realShot("real-list-light-deep", false, 3300f)

    private fun compareShot(name: String, layout: app.selects.mobile.ui.CompareLayout) {
        val p = fixture().albums.first { it.title == "Egypt" }.photos.first()
        val copy = p.copy(id = -p.id, uri = "content://test/copy")
        bitmaps[copy.uri] = bitmaps.getValue(p.uri)
        reprime(listOf(p, copy))
        bitmaps[p.uri]?.let { Images.prime(p, it) }
        val item = Replacements.Done(p.id, p.uri, copy.uri, 300_000_000, Replacements.RAW, 412_000_000, 62_000_000)
        shot(name) { app.selects.mobile.ui.CompareContent(item, p, false, {}, {}, layout) }
    }

    @Test fun compareStacked() = compareShot("compare-stacked", app.selects.mobile.ui.CompareLayout.STACKED)

    @Test fun compareSlider() = compareShot("compare-slider", app.selects.mobile.ui.CompareLayout.SLIDER)

    @Test fun updateNotice() {
        val state = journeyState()
        val r = Release(7, "0.3.1", "", 124_000_000, "", "Trip map and a calmer home")
        shellShot("update-notice", 0) { pad -> AlbumsScreen(state, pad, {}, {}, {}, {}, {}, {}, notice = { app.selects.mobile.ui.UpdateNotice(UpdateState(release = r, progress = 0.4f)) {} }) }
    }

    private fun journeyScreen(name: String, scrollDp: Float = 0f) {
        val state = journeyState()
        val journey = state.albums.first { it.group.kind == GroupKind.JOURNEY }
        val chapters = journey.group.chapters.map { k -> state.albums.first { it.key == k } }
        reprime(chapters.mapNotNull { state.culls[it.key]?.covers?.firstOrNull() } + state.culls[journey.key]!!.best.take(4).map { it.photo })
        shellShot(name, 0, scrollDp) { pad ->
            JourneyScreen(journey, state.culls[journey.key], chapters, state, pad, { p -> if (p.latitude!! < 30.0 && p.longitude!! < 33.0) "Luxor" else if (p.longitude!! > 34.0) "Petra" else "Cairo" }, {}, { _, _ -> }, {}, {}, {})
        }
    }

    @Test fun journeyHomeLight() = journeyHome("journey-home-light", 380f)

    @Test @Config(qualifiers = "+night") fun journeyHomeDark() = journeyHome("journey-home-dark", 380f)

    @Test fun journeyLight() = journeyScreen("journey-light")

    @Test @Config(qualifiers = "+night") fun journeyDark() = journeyScreen("journey-dark")

    @Test fun journeyChaptersLight() = journeyScreen("journey-chapters-light", 700f)

    @Test @Config(qualifiers = "+night") fun journeyChaptersDark() = journeyScreen("journey-chapters-dark", 700f)

    // ---- Glass system (Dec 2026): the floating tab bar shell, light and dark, scrolled ----------

    private val systemBars = PaddingValues(top = 36.dp, bottom = 24.dp)
    private val glassTabs =
        listOf(
            app.selects.mobile.ui.design.TabItem("Trips", androidx.compose.material.icons.Icons.Outlined.AutoAwesomeMosaic),
            app.selects.mobile.ui.design.TabItem("People", androidx.compose.material.icons.Icons.Outlined.People),
            app.selects.mobile.ui.design.TabItem("Clean up", androidx.compose.material.icons.Icons.Outlined.CleaningServices),
        )

    /** Renders a screen inside the real shell (glass tab bar over edge-to-edge content), optionally scrolled. */
    private fun shellShot(name: String, tab: Int, scrollDp: Float = 0f, screen: @Composable (PaddingValues) -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SelectsTheme {
                app.selects.mobile.ui.design.GlassTabHost(glassTabs, tab, {}, showTabBar = true, systemBars = systemBars) { screen(it) }
            }
        }
        repeat(20) { compose.mainClock.advanceTimeBy(100) }
        if (scrollDp > 0f) {
            val px = scrollDp * compose.activity.resources.displayMetrics.density
            compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
                .onFirst()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, px) }
            repeat(10) { compose.mainClock.advanceTimeBy(100) }
        }
        compose.mainClock.advanceTimeBy(16)
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bitmap))
        File(out, "$name.png").also { it.parentFile?.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun glassTrip(name: String, scrollDp: Float = 0f) {
        val (album, cull) = selectionTrip()
        val all = album.photos
        reprime(all)
        shellShot(name, 0, scrollDp) { pad ->
            TripScreen(album, cull, pad, { selectionPlace(it, all) }, {}, { _, _ -> }, {}, {}, {}, {}, teach = {}, carousel = {}, friends = {}, extras = all.take(3))
        }
    }

    private fun glassCleanup(name: String, scrollDp: Float = 0f) {
        val base = spaceState()
        val p = base.albums.flatMap { it.photos }
        val state = base.copy(totals = Saved.Totals(3_900_000_000, 812), space = base.space.copy(protectedPhotos = p.subList(38, 42)))
        reprime(piles(state.albumCleanup).flatMap { it.photos.take(1) })
        shellShot(name, 2, scrollDp) { pad -> CleanupScreen(state, pad, {}, {}, {}, openKind = { _, _ -> }) }
    }

    @Test fun glassTripLight() = glassTrip("trip-light")

    @Test @Config(qualifiers = "+night") fun glassTripDark() = glassTrip("trip-dark")

    @Test fun glassTripLightScrolled() = glassTrip("trip-light-scrolled", 560f)

    @Test @Config(qualifiers = "+night") fun glassTripDarkScrolled() = glassTrip("trip-dark-scrolled", 560f)

    @Test @Config(qualifiers = "+night") fun glassTripDarkDeep() = glassTrip("trip-dark-deep", 1300f)

    @Test @Config(fontScale = 1.3f) fun glassTripFontScale() = glassTrip("trip-light-font130")

    @Test @Config(fontScale = 1.3f) fun glassTripFontScaleScrolled() = glassTrip("trip-light-font130-scrolled", 560f)

    /** Reduce transparency (and every phone below API 31): glass becomes the solid 96% surface. */
    @Test
    @Config(qualifiers = "+night")
    fun glassTripDarkSolid() {
        Appearance.reduceTransparency = true
        try { glassTrip("trip-dark-scrolled-solid", 560f) } finally { Appearance.reduceTransparency = false }
    }

    @Test
    fun glassTripLightSolid() {
        Appearance.reduceTransparency = true
        try { glassTrip("trip-light-scrolled-solid", 560f) } finally { Appearance.reduceTransparency = false }
    }

    @Test fun glassCleanupLight() = glassCleanup("cleanup-light")

    @Test @Config(qualifiers = "+night") fun glassCleanupDark() = glassCleanup("cleanup-dark")

    @Test @Config(qualifiers = "+night") fun glassCleanupDarkScrolled() = glassCleanup("cleanup-dark-scrolled", 300f)

    // ---- Glass clean-up pages: a pile, sets, the regret check, Free it, trash, videos, Only them ----

    /** Photo [i], reusing the samples cyclically (with fresh ids) when a screen needs more than there are. */
    private fun List<Photo>.cyc(i: Int): Photo = this[i % size].let { if (i < size) it else it.copy(id = it.id + 100_000L * (i / size)) }

    /** The keep-first clean-up fixture, safe with any number of samples. */
    private fun glassCleanState(): UiState {
        val state = fixture()
        val p = state.albums.flatMap { it.photos }
        fun at(i: Int) = p.cyc(i)
        fun burst(from: Int, start: Long, best: Int = -1) =
            (0 until 4).map { k -> at(from + k).copy(taken = start + k * 2_900L, detail = if (k == 0) 0.02 else 0.012 - k * 0.002, burstBest = k == best, score = 80 - k * 6) }
        val sets = listOf(burst(0, 1_743_400_000_000L, best = 0), burst(4, 1_743_500_000_000L), burst(8, 1_743_600_000_000L)).map { b ->
            CleanupGroup(Cleanup.SIMILAR, b[0], b.drop(1), b.drop(1).associate { it.id to Cleanup.retakeWhy(b[0], it) })
        }
        val now = System.currentTimeMillis()
        val soft = (16 until 25).map { at(it) }.mapIndexed { i, x -> x.copy(detail = 0.00003 + i * 0.00001) }
        fun copyOf(x: Photo, album: String) = x.copy(id = x.id + 500, uri = x.uri + "-copy", album = album).also { c -> bitmaps[x.uri]?.let { bitmaps[c.uri] = it } }
        val wa = copyOf(at(28), "WhatsApp Images")
        val dl = copyOf(at(30), "Download")
        val dl2 = copyOf(at(30), "Telegram").copy(id = at(30).id + 900)
        val groups =
            sets +
                CleanupGroup(Cleanup.EXACT, at(28), listOf(wa), mapOf(wa.id to "Identical file")) +
                CleanupGroup(Cleanup.EXACT, at(30), listOf(dl, dl2), mapOf(dl.id to "Identical file", dl2.id to "Identical file")) +
                CleanupGroup(Cleanup.LOW_DETAIL, null, soft, soft.associate { it.id to Cleanup.lowDetailWhy(it.detail!!, 0.0011) }) +
                CleanupGroup(Cleanup.SCREENSHOTS, null, (22 until 28).map { at(it) }, (22 until 28).associate { at(it).id to "Screenshot, %,d days old".format(40 + it * 27) })
        val replaced =
            listOf(
                Replacements.Done(at(34).id, at(34).uri, "c1", 2_400_000_000, Replacements.VIDEO, originalBytes = 3_100_000_000, copyBytes = 700_000_000, durationMs = 412_000),
                Replacements.Done(at(35).id, at(35).uri, "c2", 1_650_000_000, Replacements.CUT, originalBytes = 1_720_000_000, copyBytes = 70_000_000, fromMs = 62_000, toMs = 86_000, durationMs = 190_000),
                Replacements.Done(at(36).id, at(36).uri, "c3", 860_000_000, Replacements.VIDEO, originalBytes = 1_180_000_000, copyBytes = 320_000_000, durationMs = 151_000),
                Replacements.Done(at(37).id, at(37).uri, "c4", 21_000_000, Replacements.RAW, originalBytes = 27_000_000, copyBytes = 6_000_000),
            )
        val videos = (1..6).map { i -> Video(9000L + i, at(i * 3).uri, "VID_$i.mp4", (400L + i * 90) * 1024 * 1024, (40L + i * 70) * 1000, 3840, 2160, at(i * 3).taken, if (i % 2 == 0) "Camera" else "Leh trip", "DCIM/Camera/") }
        val cleared = (0 until 9).map { at(it) }.mapIndexed { i, x -> ClearedItem(x.id, x.uri, x.name, 3_000_000, System.currentTimeMillis() + (i * 3 + 2) * 86_400_000L, i % 4 == 1, taken = 1_741_600_000_000 - i * 9_000_000_000, durationMs = if (i % 4 == 1) 83_000 else 0) }
        return state.copy(
            albumCleanup = groups,
            space = Space(loaded = true, bigVideos = videos, longVideos = videos.take(4), rawCopies = (20 until 32).map { at(it) }, replaced = replaced, protectedPhotos = (38 until 50).map { at(it) }, cleared = cleared),
        )
    }

    private fun cleanShot(name: String, photos: List<Photo>, scrollDp: Float = 0f, screen: @Composable (PaddingValues) -> Unit) {
        reprime(photos)
        shellShot(name, 2, scrollDp, screen)
    }

    private fun retakes(name: String, confirmed: Boolean) {
        val state = glassCleanState()
        val sets = state.albumCleanup.filter { it.kind == Cleanup.SIMILAR }
        val eyes = mapOf(sets[0].keeper!!.id to PhotoSignals(faces = 2, eyesClosed = 0), sets[0].candidates[0].id to PhotoSignals(faces = 2, eyesClosed = 1))
        val pre = if (confirmed) sets[0].candidates.map { it.id }.toSet() else null
        cleanShot(name, sets.flatMap { listOfNotNull(it.keeper) + it.candidates }) { pad ->
            CleanKindScreen(Cleanup.SIMILAR, state.albumCleanup, pad, {}, { _, _ -> }, {}, signals = { eyes[it] }, preselected = pre)
        }
    }

    @Test fun cleanRetakesLight() = retakes("clean-retakes-light", false)

    @Test @Config(qualifiers = "+night") fun cleanRetakesDark() = retakes("clean-retakes-dark", false)

    @Test fun cleanRetakesConfirmedLight() = retakes("clean-retakes-confirmed-light", true)

    @Test @Config(qualifiers = "+night") fun cleanRetakesConfirmedDark() = retakes("clean-retakes-confirmed-dark", true)

    private fun pile(name: String) {
        val state = glassCleanState()
        val soft = state.albumCleanup.single { it.kind == Cleanup.LOW_DETAIL }.candidates
        cleanShot(name, soft) { pad ->
            CleanKindScreen(Cleanup.LOW_DETAIL, state.albumCleanup, pad, {}, { _, _ -> }, {}, likeThis = { _, _ -> null }, spare = { _, _ -> }, preselected = soft.take(3).map { it.id }.toSet())
        }
    }

    @Test fun cleanPileLight() = pile("clean-pile-light")

    @Test @Config(qualifiers = "+night") fun cleanPileDark() = pile("clean-pile-dark")

    private fun exact(name: String) {
        val state = glassCleanState()
        cleanShot(name, state.albumCleanup.filter { it.kind == Cleanup.EXACT }.flatMap { listOfNotNull(it.keeper) + it.candidates }) { pad ->
            CleanKindScreen(Cleanup.EXACT, state.albumCleanup, pad, {}, { _, _ -> }, {})
        }
    }

    /** The longest title in large type: set smaller beside Back, not cut. */
    private fun longTitle(name: String, scrollDp: Float = 0f) {
        val state = glassCleanState()
        val photos = state.albumCleanup.flatMap { it.candidates }.distinctBy { it.id }
        cleanShot(name, photos, scrollDp) { pad -> CleanKindScreen(Cleanup.DONE, listOf(CleanupGroup(Cleanup.DONE, null, photos)), pad, {}, { _, _ -> }, {}) }
    }

    @Test @Config(fontScale = 1.3f) fun longTitleFontScale() = longTitle("long-title-font130")

    @Test @Config(qualifiers = "+ar-ldrtl") fun longTitleRightToLeft() = longTitle("long-title-rtl")

    @Test @Config(qualifiers = "+ar-ldrtl") fun longTitleRightToLeftScrolled() = longTitle("long-title-rtl-scrolled", 300f)

    @Test fun longTitleScrolled() = longTitle("long-title-scrolled", 300f)

    @Test
    fun anUpdateCountsOnlyWhatChanged() {
        fun row(id: String, bytes: Long, status: app.selects.mobile.ml.ModelStatus) =
            app.selects.mobile.ml.ModelRow(
                app.selects.mobile.ml.ModelSpec(id, id, "", "2", "tflite", id, listOf(app.selects.mobile.ml.ModelFile(id, "", "", bytes)), app.selects.mobile.ml.InputSpec("image")),
                "1",
                status,
            )
        val rows = listOf(row("a", 300, app.selects.mobile.ml.ModelStatus.READY), row("b", 20, app.selects.mobile.ml.ModelStatus.UPDATE_AVAILABLE), row("c", 5, app.selects.mobile.ml.ModelStatus.NOT_INSTALLED))
        org.junit.Assert.assertEquals(25L, app.selects.mobile.ui.toFetch(rows).sumOf { it.spec.bytes })
    }

    @Test fun cleanExactLight() = exact("clean-exact-light")

    @Test @Config(qualifiers = "+night") fun cleanExactDark() = exact("clean-exact-dark")

    /** The regret check as its sheet looks over the pile (a real ModalBottomSheet is its own window). */
    private fun regret(name: String) {
        val state = glassCleanState()
        val going = state.albumCleanup.flatMap { it.candidates }.distinctBy { it.id }.mapIndexed { i, p -> p.copy(score = 40 + (i * 37) % 50, bytes = 11_000_000) }
        val picks = Cleanup.regretPicks(going, 6)
        val cleared = going.map { it.id }.toSet() - picks[1].id
        val soft = state.albumCleanup.single { it.kind == Cleanup.LOW_DETAIL }.candidates
        cleanShot(name, picks + soft.take(6)) { pad ->
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                CleanKindScreen(Cleanup.LOW_DETAIL, state.albumCleanup, pad, {}, { _, _ -> }, {}, preselected = soft.map { it.id }.toSet())
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.32f)))
                val glass = Selects.glass
                androidx.compose.foundation.layout.Column(
                    androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer, Corners.Sheet)
                        .border(1.dp, glass.hairline, Corners.Sheet)
                        .padding(top = app.selects.mobile.ui.Space.s, bottom = app.selects.mobile.ui.Space.m + pad.calculateBottomPadding())
                ) {
                    androidx.compose.foundation.layout.Box(
                        androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.CenterHorizontally).padding(bottom = app.selects.mobile.ui.Space.xs).size(36.dp, 4.dp)
                            .background(androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), Corners.Pill)
                    )
                    RegretCheck(going, going.size, picks, cleared, {}, { _, _ -> }, {}, {})
                }
            }
        }
    }

    @Test fun cleanRegretLight() = regret("clean-regret-light")

    @Test @Config(qualifiers = "+night") fun cleanRegretDark() = regret("clean-regret-dark")

    private fun replaced(name: String) {
        val state = glassCleanState()
        cleanShot(name, state.space.replaced.map { Photo(it.original, it.originalUri, "", "ready", null, null, null, "unreviewed", null) }) { pad -> ReplacedScreen(state.space.replaced, pad, {}) {} }
    }

    @Test
    fun keepOriginalsAsksFirst() {
        val state = glassCleanState()
        var kept: Set<String>? = null
        compose.setContent { SelectsTheme { ReplacedScreen(state.space.replaced, PaddingValues(), {}, keep = { kept = it }) { error("nothing is cleared") } } }
        compose.onNodeWithText("Tick all").performClick()
        compose.onNodeWithText("Keep").performClick()
        compose.waitForIdle()
        org.junit.Assert.assertNull("asked first", kept)
        compose.onNode(androidx.compose.ui.test.hasText("Delete cop", substring = true) and androidx.compose.ui.test.hasClickAction()).performClick()
        org.junit.Assert.assertEquals(state.space.replaced.filter { !it.isCut }.map { it.key }.toSet(), kept)
    }

    @Test fun cleanReplacedLight() = replaced("clean-replaced-light")

    @Test @Config(qualifiers = "+night") fun cleanReplacedDark() = replaced("clean-replaced-dark")

    @Test fun cleanClearedChosen() = clearedShot("clean-cleared-chosen", some = true)

    private fun clearedShot(name: String, some: Boolean = false) {
        val state = glassCleanState()
        val chosen = if (some) state.space.cleared.take(2).map { it.id }.toSet() else emptySet()
        cleanShot(name, state.space.cleared.map { it.asPhoto() }) { pad -> ClearedScreen(state.space.cleared, pad, {}, start = chosen) }
    }

    /**
     * The large title collapsing into the top bar is a transform driven by the scroll (translate +
     * scale, not a fade): frames of one pushed page at 0, 25, 50 and 100dp of scroll.
     */
    @Test
    @Config(qualifiers = "+h520dp") // Short enough that three stacks scroll.
    fun glassTitleCollapseFrames() {
        val state = glassCleanState()
        val sets = state.albumCleanup.filter { it.kind == Cleanup.SIMILAR }
        reprime(sets.flatMap { listOfNotNull(it.keeper) + it.candidates })
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SelectsTheme {
                app.selects.mobile.ui.design.GlassTabHost(glassTabs, 2, {}, showTabBar = true, systemBars = systemBars) { pad ->
                    CleanKindScreen(Cleanup.SIMILAR, state.albumCleanup, pad, {}, { _, _ -> }, {})
                }
            }
        }
        repeat(20) { compose.mainClock.advanceTimeBy(100) }
        val density = compose.activity.resources.displayMetrics.density
        var at = 0f
        val frames = ArrayList<Bitmap>()
        for (dp in listOf(0f, 25f, 50f, 100f)) {
            if (dp > at) {
                compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
                    .onFirst()
                    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, (dp - at) * density) }
                at = dp
            }
            repeat(10) { compose.mainClock.advanceTimeBy(100) }
            compose.mainClock.advanceTimeBy(16)
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            frames += bitmap
            File(out, "collapse-${dp.toInt()}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        // The top bar band (status bar + 56dp row) must change between frames: the title moves in.
        val band = ((36 + 56) * density).toInt()
        fun bandOf(b: Bitmap) = IntArray(b.width * band).also { b.getPixels(it, 0, b.width, 0, 0, b.width, band) }
        for (i in 1 until frames.size) org.junit.Assert.assertFalse(bandOf(frames[i - 1]).contentEquals(bandOf(frames[i])))
    }

    /** The same pages with their items under the trips they were taken on. */
    private fun tripsOf(taken: List<Long>): List<TripSpan> {
        val at = taken.filter { it > 0 }.sorted()
        val third = at.size / 3
        return listOf(
            TripSpan("a", "Ladakh", "26 Mar – 2 Apr ’26", at[at.size - third], at.last()),
            TripSpan("b", "Munnar and Alleppey", "12–16 Jan ’26", at[third], at[at.size - third - 1]),
        )
    }

    private fun clearedByTrip(name: String) {
        val state = glassCleanState()
        cleanShot(name, state.space.cleared.map { it.asPhoto() }) { pad ->
            ClearedScreen(state.space.cleared, pad, {}, start = state.space.cleared.take(3).map { it.id }.toSet(), trips = tripsOf(state.space.cleared.map { it.taken }))
        }
    }

    @Test fun tripClearedLight() = clearedByTrip("trip-cleared-light")

    @Test @Config(qualifiers = "+night") fun tripClearedDark() = clearedByTrip("trip-cleared-dark")

    /** "By trip" tapped, then one trip chosen: the button is about that trip alone. */
    @Test
    fun tripVideosNarrowToOneTrip() {
        val state = glassCleanState()
        val videos = state.space.bigVideos.mapIndexed { i, v -> v.copy(taken = 1_741_600_000_000 - i * 9_000_000_000) }
        val trips = tripsOf(videos.map { it.taken })
        var asked: List<Long>? = null
        reprime(videos.map { it.asPhoto() })
        compose.setContent { SelectsTheme { BigVideosScreen(videos, PaddingValues(0.dp), {}, trips) { ids, _ -> asked = ids } } }
        compose.onNodeWithText("By trip").performClick()
        compose.waitForIdle()
        shootNow("trip-videos")
        compose.onAllNodes(androidx.compose.ui.test.hasText("Ladakh") and androidx.compose.ui.test.hasClickAction()).onFirst().performClick()
        compose.waitForIdle()
        shootNow("trip-videos-one")
        compose.onNodeWithText("Shrink").performClick()
        compose.waitForIdle()
        org.junit.Assert.assertEquals(videos.filter { it.taken >= trips[0].from }.map { it.id }.toSet(), asked!!.toSet())
    }

    private fun shootNow(name: String) {
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bitmap))
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** A sheet is in a window of its own. */
    private fun shootSheet(name: String) {
        val view = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bitmap))
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** A real sheet, in its own window: its edge goes around it, not along the top of the screen. */
    @Test
    @Config(qualifiers = "+night")
    fun sheetEdgeIsAroundTheSheet() {
        compose.setContent {
            SelectsTheme {
                app.selects.mobile.ui.design.GlassSheet({}, title = "Shrink 12 photos?") {
                    app.selects.mobile.ui.design.SheetText("Every take stays, at the same resolution, in about half the space.")
                    app.selects.mobile.ui.design.SheetButtons("Cancel", {}, "Shrink") {}
                }
            }
        }
        compose.waitForIdle()
        val view = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bitmap))
        File(out, "sheet-edge.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val edge = compose.onNodeWithTag(app.selects.mobile.ui.design.SHEET_TAG).fetchSemanticsNode().boundsInWindow
        org.junit.Assert.assertTrue("$edge in ${view.height}", edge.top > view.height / 3f && edge.bottom >= view.height - 2)
        // The edge is lighter than the sheet just under it, and nothing is drawn along the top of the screen.
        val x = view.width / 2
        fun light(y: Int) = android.graphics.Color.luminance(bitmap.getPixel(x, y))
        org.junit.Assert.assertTrue(light(edge.top.toInt()) > light(edge.top.toInt() + 12))
        org.junit.Assert.assertEquals(light(40), light(0), 0.001f)
    }

    /** Reject shows at once, before the library has written it down, and a second tap takes it back. */
    @Test
    @Config(qualifiers = "+night")
    fun rejectShowsAtOnce() {
        val asked = mutableListOf<String>()
        val photos = glassCleanState().space.protectedPhotos.map { it.copy(decision = "unreviewed") }
        reprime(photos)
        compose.setContent { SelectsTheme { Viewer(photos, 2, {}) { _, d -> asked += d } } }
        compose.onNodeWithText("Reject").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Rejected").assertExists()
        shootNow("viewer-rejected")
        compose.onNodeWithText("Keep").performClick()
        compose.waitForIdle()
        shootNow("viewer-kept")
        compose.onNodeWithText("Kept").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Reject").assertExists()
        org.junit.Assert.assertEquals(listOf("reject", "keep", "unreviewed"), asked)
    }

    private fun asked(cards: List<PersonCard>, n: Int = 3) =
        cards.take(n).mapIndexed { i, c -> cards[(i + 1) % cards.size].let { IsThisPerson(it.face!!.copy(id = 5000L + i), it.cover!!, c) } }

    private fun askShot(name: String, n: Int = 3) {
        val cards = fixture().people.filter { it.face != null && it.cover != null }
        reprime(cards.mapNotNull { it.cover })
        pushedShot(name) { pad -> app.selects.mobile.ui.IsThisScreen(asked(cards, n), null, pad, {}, IsThisAnswers({ _, _ -> }, { _, _ -> }, {}, {})) }
    }

    @Test fun isThisLight() = askShot("is-this")

    @Test @Config(qualifiers = "+night") fun isThisDark() = askShot("is-this-dark")

    @Test fun isThisDone() = askShot("is-this-done", 0)

    @Test
    fun facesAreCheckedOneAfterTheOther() {
        val cards = fixture().people.filter { it.face != null && it.cover != null }
        val queue = androidx.compose.runtime.mutableStateOf(asked(cards))
        val told = mutableListOf<String>()
        compose.setContent {
            SelectsTheme {
                app.selects.mobile.ui.IsThisScreen(queue.value, cards[0].person.id, PaddingValues(), {}, IsThisAnswers({ f, p -> told += "$f is $p" }, { f, p -> told += "$f is not $p" }, { told += "$it skipped" }, { told += "undo" }), { told += "finished" })
            }
        }
        val ids = cards.map { it.person.id }
        compose.onAllNodes(androidx.compose.ui.test.hasText("Is this you?"))[0].assertExists()
        compose.onNodeWithText("Yes").performClick()
        // The list behind gets shorter: the next one is still the next one.
        queue.value = queue.value.drop(1)
        compose.waitForIdle()
        compose.onNodeWithText("2 of 3").assertExists()
        compose.onNodeWithText("No").performClick()
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("2 of 3").assertExists()
        compose.onNodeWithText("Skip").performClick()
        compose.onNodeWithText("Yes").performClick()
        compose.onNodeWithText("All done").assertExists()
        org.junit.Assert.assertEquals(listOf("5000 is ${ids[0]}", "5001 is not ${ids[1]}", "undo", "5001 skipped", "5002 is ${ids[2]}"), told)
    }

    @Test fun emptyProtected() = pushedShot("empty-protected") { pad -> ProtectedScreen(emptyList(), pad, {}, { _, _ -> }) {} }

    @Test
    fun emptyWithout() {
        val state = fixture()
        reprime(state.people.mapNotNull { it.cover })
        pushedShot("empty-without") { pad -> app.selects.mobile.ui.WithoutScreen(state.people, state.people.first().person.id, pad, {}, { emptyList<Photo>() to emptyList() }, { _, _ -> }, {}) }
    }

    /** Who a face is: the photo with that face ringed. */
    @Test
    fun whoIsThisOne() {
        val cards = fixture().people.filter { it.face != null && it.cover != null }
        reprime(cards.mapNotNull { it.cover })
        compose.setContent { SelectsTheme { app.selects.mobile.ui.WhoSheet(cards[0].cover, cards[0].face, cards.drop(1), null, emptyList(), {}, {}, {}, {}) {} } }
        compose.waitForIdle()
        shootSheet("who-sheet")
    }

    @Test
    fun peopleInAPhoto() {
        val cards = fixture().people.filter { it.face != null && it.cover != null }
        val photo = cards[0].cover!!.copy(source = "gallery")
        reprime(cards.mapNotNull { it.cover })
        val here = listOf(app.selects.mobile.ui.InPhoto(cards[0].face, cards[0].person.id, "You"), app.selects.mobile.ui.InPhoto(cards[0].face!!.copy(id = 77, x = .1f), null, "No name"), app.selects.mobile.ui.InPhoto(null, cards[1].person.id, "Palak"))
        val removed = mutableListOf<Long>()
        val nobody = mutableListOf<Long>()
        var finished = 0
        val who = app.selects.mobile.ui.PhotoWho(cards, cards[0].person.id, { here }, { _, _ -> }, { _, _ -> }, { nobody += it.id }, { _, _ -> }, { _, id -> removed += id }, { finished++ })
        shot("photo-people-button") { Viewer(listOf(photo), 0, {}, who = who) { _, _ -> } }
        compose.onNodeWithContentDescription("People in this photo").performClick()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        shootNow("photo-people")
        compose.onNodeWithText("You").assertExists()
        compose.onNodeWithText("Add name").assertExists()
        compose.onNodeWithText("Keep").assertDoesNotExist()
        compose.onNodeWithText("Remove Palak").performClick()
        compose.waitForIdle()
        org.junit.Assert.assertEquals(listOf(cards[1].person.id), removed)
        compose.onNodeWithText("Add name").performClick()
        compose.waitForIdle()
        shootSheet("photo-people-who")
        compose.onNodeWithText("Nobody I know").performClick()
        compose.waitForIdle()
        org.junit.Assert.assertEquals(listOf(77L), nobody)
        compose.onNodeWithText("Done").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Keep").assertExists()
        org.junit.Assert.assertEquals(1, finished)
    }

    @Test
    fun namesOnAPhotoKeepOutOfEachOthersWay() {
        fun rect(x: Float, y: Float, s: Float = 100f) = androidx.compose.ui.geometry.Rect(x, y, x + s, y + s)
        val area = androidx.compose.ui.geometry.Size(1000f, 1000f)
        val name = androidx.compose.ui.geometry.Size(160f, 40f)
        // Two faces that touch, one at the foot of the screen, one out of sight and one of a crowd.
        val faces = listOf(rect(400f, 400f), rect(460f, 400f), rect(10f, 890f), rect(1200f, 10f), rect(430f, 400f))
        val at = app.selects.mobile.ui.placeNames(faces, faces.map { name }, listOf(true, true, true, true, false), area, 4f)
        val placed = at.filterNotNull().map { androidx.compose.ui.geometry.Rect(it, name) }
        org.junit.Assert.assertEquals(3, placed.size)
        org.junit.Assert.assertNull(at[3])
        org.junit.Assert.assertNull("no room for one without a name", at[4])
        placed.forEachIndexed { i, a -> org.junit.Assert.assertTrue(a.left >= 0 && a.bottom <= 1000 && placed.drop(i + 1).none { it.overlaps(a) }) }
        // Three names for the same two lines: the third finds another.
        val near = listOf(rect(0f, 100f, 40f), rect(50f, 100f, 40f), rect(100f, 100f, 40f))
        val three = app.selects.mobile.ui.placeNames(near, near.map { name }, listOf(true, true, true), androidx.compose.ui.geometry.Size(200f, 300f), 4f).map { androidx.compose.ui.geometry.Rect(it!!, name) }
        org.junit.Assert.assertTrue(three.indices.none { i -> three.drop(i + 1).any { it.overlaps(three[i]) } })
        // A wide photo in a tall window, zoomed twice about its middle.
        val f = app.selects.mobile.faces.Face(1, 1, 0.5f, 0.5f, 0.1f, 0.2f, 1f, 90, 0f, 0f, null, 1)
        val r = app.selects.mobile.ui.faceOnScreen(f, 2f, androidx.compose.ui.geometry.Size(1000f, 2000f), 2f, androidx.compose.ui.geometry.Offset(10f, 0f))
        org.junit.Assert.assertEquals(androidx.compose.ui.geometry.Rect(510f, 1000f, 710f, 1200f), r)
    }

    private fun totalsShot(name: String) {
        val state =
            glassCleanState().copy(
                totals =
                    Saved.Totals(
                        48_900_000_000, 3_412, 6_200_000_000,
                        mapOf(Saved.Kind.CLEARED to Saved.Part(9_800_000_000, 1_204), Saved.Kind.VIDEO to Saved.Part(21_400_000_000, 61), Saved.Kind.PHOTO to Saved.Part(700_000_000, 240)),
                        Saved.Part(17_000_000_000, 1_907), 312, 1_088,
                    )
            )
        cleanShot(name, emptyList()) { pad -> app.selects.mobile.ui.TotalsScreen(state, pad) {} }
    }

    @Test fun totalsLight() = totalsShot("totals-light")

    @Test @Config(qualifiers = "+night") fun totalsDark() = totalsShot("totals-dark")

    @Test fun cleanClearedLight() = clearedShot("clean-cleared-light")

    @Test @Config(qualifiers = "+night") fun cleanClearedDark() = clearedShot("clean-cleared-dark")

    private fun protectedShot(name: String) {
        val state = glassCleanState()
        cleanShot(name, state.space.protectedPhotos) { pad -> ProtectedScreen(state.space.protectedPhotos, pad, {}, { _, _ -> }) {} }
    }

    @Test fun cleanProtectedLight() = protectedShot("clean-protected-light")

    @Test @Config(qualifiers = "+night") fun cleanProtectedDark() = protectedShot("clean-protected-dark")

    private fun bigVideosShot(name: String) {
        val state = glassCleanState()
        cleanShot(name, state.space.bigVideos.map { it.asPhoto() }) { pad -> BigVideosScreen(state.space.bigVideos, pad, {}) { _, _ -> } }
    }

    @Test fun cleanBigVideosLight() = bigVideosShot("clean-big-videos-light")

    @Test @Config(qualifiers = "+night") fun cleanBigVideosDark() = bigVideosShot("clean-big-videos-dark")

    private fun longVideosShot(name: String) {
        val state = glassCleanState()
        cleanShot(name, state.space.longVideos.map { it.asPhoto() }) { pad -> LongVideosScreen(state.space.longVideos, pad, {}, { null }) { _, _, _ -> } }
    }

    @Test fun cleanLongVideosLight() = longVideosShot("clean-long-videos-light")

    @Test @Config(qualifiers = "+night") fun cleanLongVideosDark() = longVideosShot("clean-long-videos-dark")

    private fun rawCopiesShot(name: String) {
        val state = glassCleanState()
        val raws = state.space.rawCopies
        cleanShot(name, raws) { pad ->
            // Two ticked, so Going and the bar's summary show.
            RawScreen(true, raws, pad, {}, { _, _ -> }) {}
        }
    }

    @Test fun cleanRawCopiesLight() = rawCopiesShot("clean-raw-copies-light")

    @Test @Config(qualifiers = "+night") fun cleanRawCopiesDark() = rawCopiesShot("clean-raw-copies-dark")

    private fun onlyThemShot(name: String) {
        val state = glassCleanState()
        val p = state.albums.flatMap { it.photos }
        val photos = (0 until 12).map { p.cyc(it * 2 + 1) }
        val card = state.people[1]
        cleanShot(name, photos + listOfNotNull(card.cover)) { pad -> OnlyThemScreen(card, photos, pad, {}, { _, _ -> }) {} }
    }

    @Test fun cleanOnlyThemLight() = onlyThemShot("clean-only-them-light")

    @Test @Config(qualifiers = "+night") fun cleanOnlyThemDark() = onlyThemShot("clean-only-them-dark")

    // ---- Glass people, story, share, taste, review, bursts ---------------------------------------

    private fun glassPeople(name: String, scrollDp: Float = 0f) {
        val state = fixture().copy(peopleLoaded = true)
        reprime(state.people.mapNotNull { it.cover })
        shellShot(name, 1, scrollDp) { pad -> PeopleScreen(state, pad, null, {}, {}) }
    }

    @Test fun glassPeopleLight() = glassPeople("people-light")

    @Test @Config(qualifiers = "+night") fun glassPeopleDark() = glassPeople("people-dark")

    private fun glassPerson(name: String) {
        val state = fixture()
        val card = state.people[1].let { it.copy(person = it.person.copy(named = true)) }
        val photos = state.albums.flatMap { it.photos }.take(24)
        reprime(photos + listOfNotNull(card.cover))
        pushedShot(name) { pad -> PersonScreen(card, state, pad, photos, {}, { _, _ -> }, {}, {}, {}, {}, {}, {}, 6, {}, together = photos.take(5).map { it.id }.toSet()) }
    }

    private fun withoutShot(name: String) {
        val state = fixture()
        val photos = state.albums.flatMap { it.photos }.distinctBy { it.id }.take(18)
        reprime(photos + state.people.mapNotNull { it.cover })
        pushedShot(name) { pad -> app.selects.mobile.ui.WithoutScreen(state.people, state.people.first().person.id, pad, {}, { photos.take(14) to photos.drop(14) }, { _, _ -> }, {}) }
    }

    @Test fun withoutLight() = withoutShot("without-light")

    @Test @Config(qualifiers = "+night") fun withoutDark() = withoutShot("without-dark")

    @Test
    fun flipbookLight() {
        val state = fixture()
        val photos = state.albums.flatMap { it.photos }.distinctBy { it.id }.take(12)
        val face = app.selects.mobile.faces.Face(1, 1, 0.4f, 0.4f, 0.2f, 0.2f, 1f, 200, 0f, 0f, null, 1)
        val page = Bitmap.createBitmap(405, 720, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(90, 120, 150)) }
        pushedShot("flipbook-light") { pad -> app.selects.mobile.ui.FlipbookScreen("Tsering", pad, {}, { app.selects.mobile.story.Flipbook.book(photos.mapIndexed { i, p -> p.copy(taken = 1_700_000_000_000 + i * 90_000_000L) }, photos.associate { it.id to listOf(face) }, 1) }, ready = listOf(page)) }
    }

    @Test
    fun flipbookTakesAPhotoOut() {
        val photos = fixture().albums.flatMap { it.photos }.distinctBy { it.id }.take(12)
        val face = app.selects.mobile.faces.Face(1, 1, 0.4f, 0.4f, 0.2f, 0.2f, 1f, 200, 0f, 0f, null, 1)
        val page = Bitmap.createBitmap(405, 720, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(90, 120, 150)) }
        var out = emptySet<Long>()
        val book = app.selects.mobile.story.Flipbook.book(photos.mapIndexed { i, p -> p.copy(taken = 1_700_000_000_000 + i * 90_000_000L) }, photos.associate { it.id to listOf(face) }, 1)
        compose.mainClock.autoAdvance = false
        compose.setContent { SelectsTheme { app.selects.mobile.ui.FlipbookScreen("Tsering", insets, {}, { book }, keepOut = { out = it }, ready = List(12) { page }) } }
        repeat(5) { compose.mainClock.advanceTimeBy(100) }
        compose.onNodeWithText("12 of 12").assertExists()
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Tsering, photo", substring = true)).performClick()
        repeat(5) { compose.mainClock.advanceTimeBy(100) }
        shootNow("flipbook-paused")
        compose.onNodeWithText("Remove").performClick()
        repeat(5) { compose.mainClock.advanceTimeBy(100) }
        org.junit.Assert.assertEquals(1, out.size)
        compose.onNodeWithText("11 of 12").assertExists()
        compose.onNodeWithText("Put back 1").performClick()
        repeat(5) { compose.mainClock.advanceTimeBy(100) }
        org.junit.Assert.assertTrue(out.isEmpty())
        compose.onNodeWithText("12 of 12").assertExists()
    }

    @Test fun glassPersonLight() = glassPerson("person-light")

    @Test @Config(qualifiers = "+night") fun glassPersonDark() = glassPerson("person-dark")

    private fun glassStory(name: String, scrollDp: Float = 0f) {
        val (album, cull, people) = shareTrip()
        reprime(album.photos)
        pushedShot(name, scrollDp) { pad -> StoryScreen(album, cull, pad, { selectionPlace(it, album.photos) }, {}, people = people, meId = 1L) { _, _ -> } }
    }

    @Test fun glassStoryLight() = glassStory("story-light")

    @Test @Config(qualifiers = "+night") fun glassStoryDark() = glassStory("story-dark")

    @Test @Config(qualifiers = "+night") fun glassStoryDarkScrolled() = glassStory("story-dark-scrolled", 400f)

    private fun glassCarousel(name: String, scrollDp: Float = 0f) {
        val (album, cull, _) = shareTrip()
        reprime(album.photos)
        pushedShot(name, scrollDp) { pad -> CarouselScreen(album, cull, pad, { selectionPlace(it, album.photos) }, {}) }
    }

    @Test fun glassCarouselLight() = glassCarousel("carousel-light")

    @Test @Config(qualifiers = "+night") fun glassCarouselDark() = glassCarousel("carousel-dark")

    @Test fun glassCarouselLightScrolled() = glassCarousel("carousel-light-scrolled", 420f)

    private fun glassFriends(name: String) {
        val (album, cull, people) = shareTrip()
        val bundles = ShareSets.friends(cull, people, 1L)
        reprime(album.photos)
        val strays = people.take(3).mapIndexed { i, c -> StrayCard(c.copy(person = c.person.copy(id = 900L + i)), album.photos.take(i + 1), if (i < 2) listOf(people[i + 1].person.id to 0.42f) else emptyList()) }
        pushedShot(name) { pad -> FriendBundlesScreen(album, bundles, pad, {}, strays, people, 1L) {} }
    }

    @Test fun glassFriendsLight() = glassFriends("friends-light")

    @Test @Config(qualifiers = "+night") fun glassFriendsDark() = glassFriends("friends-dark")

    private fun glassFriend(name: String) {
        val (_, cull, people) = shareTrip()
        val bundle = ShareSets.friends(cull, people, 1L).first()
        reprime(bundle.photos)
        pushedShot(name) { pad -> FriendBundleScreen(bundle, pad, {}) }
    }

    @Test fun glassFriendLight() = glassFriend("friend-light")

    @Test @Config(qualifiers = "+night") fun glassFriendDark() = glassFriend("friend-dark")

    private fun glassTastePair(name: String) {
        val (album, _) = selectionTrip()
        val all = album.photos
        reprime(all.take(6))
        pushedShot(name) { pad -> TasteRoundScreen(TasteRound(album.key, all.take(6)), setOf(all[1].id, all[4].id), 2, 8, pad, {}, {}, {}, {}) }
    }

    @Test fun glassTastePairLight() = glassTastePair("taste-pair-light")

    @Test @Config(qualifiers = "+night") fun glassTastePairDark() = glassTastePair("taste-pair-dark")

    @Test
    fun likedPhotos() {
        val all = selectionTrip().first.photos
        reprime(all)
        pushedShot("liked") { pad -> LikedScreen(all, pad, {}, { _, _ -> }, {}, null, {}, {}) }
    }

    private fun googleUi(batch: Boolean): GoogleUi {
        val all = selectionTrip().first.photos
        reprime(all)
        val months = setOf(java.time.YearMonth.of(2026, 11), java.time.YearMonth.of(2026, 10))
        return if (!batch) GoogleUi(GoogleBatches.Saved(null, setOf("a", "b"), months), arrived = 2, bytes = 7_400_000, free = 48L shl 30, marks = mapOf("picked" to 214, "fine" to 1_630, "weak" to 388))
        else {
            val open = GoogleBatches.Batch(1, query = "Germany June 2024", videos = true)
            GoogleUi(
                GoogleBatches.Saved(open, emptySet(), months),
                arrived = 1_204,
                bytes = 9_200_000_000,
                videos = 12,
                videoBytes = 3_100_000_000,
                free = 22L shl 30,
                plan = GoogleBatches.Plan(all.take(4), all.drop(4).map { it.copy(bytes = 900_000_000) }, all.takeLast(2)),
                sorted = open,
            )
        }
    }

    private val googleDay = java.time.LocalDate.of(2026, 12, 12)

    @Test fun googleStart() = googleUi(false).let { ui -> pushedShot("google-start") { pad -> GooglePhotosPage(ui, false, pad, {}, today = googleDay) } }

    @Test @Config(qualifiers = "+night") fun googleBatch() = googleUi(true).let { ui -> pushedShot("google-batch-dark") { pad -> GooglePhotosPage(ui, false, pad, {}, today = googleDay) } }

    @Test fun googlePlace() = googleUi(false).let { ui -> pushedShot("google-place", act = { compose.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput("Ger") }) { pad -> GooglePhotosPage(ui.copy(videosAllowed = false), false, pad, {}, today = googleDay) } }

    private fun glassTasteDone(name: String) {
        val (album, _) = selectionTrip()
        val all = album.photos
        reprime(all.take(6))
        pushedShot(name) { pad -> TasteDoneScreen(TasteOutcome(listOf(TasteChange("Rome", all.take(3), all.subList(3, 6)), TasteChange("Ladakh", all.take(1), all.subList(1, 2))), 64, 0.18, app.selects.mobile.ml.LearnedTaste.Proof(51, 64)), pad, {}, {}, {}) }
    }

    @Test fun glassTasteDoneLight() = glassTasteDone("taste-done-light")

    @Test @Config(qualifiers = "+night") fun glassTasteDoneDark() = glassTasteDone("taste-done-dark")

    private fun glassReview(name: String) {
        val state = fixture()
        val album = state.albums.first { it.title == "Egypt" }
        reprime(album.photos)
        pushedShot(name) { pad -> ReviewScreen(album, state.culls[album.key], pad, {}) { _, _ -> } }
    }

    @Test fun glassReviewLight() = glassReview("review-light")

    @Test @Config(qualifiers = "+night") fun glassReviewDark() = glassReview("review-dark")

    private fun glassRejected(name: String) {
        val state = fixture()
        val album = state.albums.first { it.title == "Egypt" }
        reprime(album.photos)
        pushedShot(name) { pad -> RejectedScreen(album, state.culls[album.key], pad, {}, { _, _ -> }, {}, {}) }
    }

    @Test fun glassRejectedLight() = glassRejected("rejected-light")

    @Test @Config(qualifiers = "+night") fun glassRejectedDark() = glassRejected("rejected-dark")

    @Test
    fun keepingAWholeBurstCanMakeItSmaller() {
        val (album, cull) = selectionTrip()
        val stack = cull.stacks.first().let { s -> s.photos.map { it.copy(name = "IMG_${it.id}.jpg", bytes = 4_000_000, source = "gallery") }.let { p -> s.copy(photos = p, pick = p.first { it.id == s.pick.id }) } }
        var kept = emptyList<Photo>()
        var smaller = emptyList<Photo>()
        compose.setContent { SelectsTheme { BurstScreen(album, listOf(stack, stack), 0, PaddingValues(), {}, { _, _ -> }, { kept = it }, shrink = { smaller = it }) } }
        compose.onNodeWithText("Keep all").performClick()
        compose.waitForIdle()
        org.junit.Assert.assertTrue("asked first", kept.isEmpty() && smaller.isEmpty())
        compose.onNodeWithText("Make smaller").performClick()
        compose.waitForIdle()
        org.junit.Assert.assertEquals(stack.photos.map { it.id }, kept.map { it.id })
        org.junit.Assert.assertEquals("the one on screen stays as it is", stack.photos.map { it.id } - stack.pick.id, smaller.map { it.id })
        smaller = emptyList()
        compose.onNodeWithText("Keep all").performClick()
        compose.onNodeWithText("Full size").performClick()
        compose.waitForIdle()
        org.junit.Assert.assertTrue(smaller.isEmpty())
    }

    private fun glassBurst(name: String) {
        val (album, cull) = selectionTrip()
        reprime(album.photos)
        pushedShot(name) { pad -> BurstScreen(album, cull.stacks, 0, pad, {}, { _, _ -> }, {}) }
    }

    @Test fun glassBurstLight() = glassBurst("burst-light")

    @Test @Config(qualifiers = "+night") fun glassBurstDark() = glassBurst("burst-dark")

    // ---- Glass system, round 2: home, albums, folders, search, viewer, settings, models, onboarding ----

    /** A pushed screen in the real shell: no tab bar, the whole height, optionally scrolled. */
    private fun pushedShot(name: String, scrollDp: Float = 0f, act: (() -> Unit)? = null, screen: @Composable (PaddingValues) -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SelectsTheme {
                app.selects.mobile.ui.design.GlassTabHost(glassTabs, 0, {}, showTabBar = false, systemBars = systemBars) { screen(it) }
            }
        }
        repeat(20) { compose.mainClock.advanceTimeBy(100) }
        act?.let {
            it()
            repeat(10) { compose.mainClock.advanceTimeBy(100) }
        }
        if (scrollDp > 0f) {
            val px = scrollDp * compose.activity.resources.displayMetrics.density
            compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
                .onFirst()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, px) }
            repeat(10) { compose.mainClock.advanceTimeBy(100) }
        }
        compose.mainClock.advanceTimeBy(16)
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bitmap))
        File(out, "$name.png").also { it.parentFile?.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Home with trips, plus months and a folder by year. */
    private fun homeState(): UiState {
        val state = fixture()
        val p = state.albums.flatMap { it.photos }
        fun other(key: String, kind: GroupKind, title: String, sub: String, year: Int, from: Int) =
            (0 until 6).map { p.cyc(from + it) }.let { ph -> Album(SmartGroup("$key", kind, ph, sub, title), title, sub, sub, ph.take(4), year, false) }
        val months =
            listOf(
                other("m1", GroupKind.MONTH, "February", "Feb 2026, 212 photos", 2026, 3),
                other("m2", GroupKind.FOLDER, "Wedding", "Dec 2025, 1,404 photos", 2026, 9),
                other("m3", GroupKind.MONTH, "January", "Jan 2026, 98 photos", 2026, 15),
                other("m4", GroupKind.MONTH, "November", "Nov 2025, 61 photos", 2025, 21),
            )
        return state.copy(albums = state.albums + months)
    }

    private fun home(name: String, scrollDp: Float = 0f) {
        val state = homeState()
        // The cache is small: months first, so the trips' picks (drawn first) are the ones that stay.
        reprime(state.albums.filter { it.group.kind != GroupKind.TRIP }.flatMap { it.covers } + state.albums.filter { it.group.kind == GroupKind.TRIP }.flatMap { a -> state.culls[a.key]?.best.orEmpty().take(1).map { it.photo } + a.covers.take(1) })
        shellShot(name, 0, scrollDp) { pad -> AlbumsScreen(state, pad, {}, {}, {}, {}, {}, {}) }
    }

    @Test fun glassHomeLight() = home("home-light")

    @Test @Config(qualifiers = "+night") fun glassHomeDark() = home("home-dark")

    @Test @Config(qualifiers = "+night") fun glassHomeDarkScrolled() = home("home-dark-scrolled", 700f)

    @Test fun glassHomeLightScrolled() = home("home-light-scrolled", 700f)

    @Test
    fun glassHomeStartingLight() {
        val state = fixture().copy(albums = emptyList(), loaded = false)
        shellShot("home-starting-light", 0) { pad -> AlbumsScreen(state, pad, {}, {}, {}, {}, {}, {}) }
    }

    private fun albumShot(name: String, scrollDp: Float = 0f) {
        val state = fixture()
        val p = state.albums.flatMap { it.photos }
        val photos = (0 until 30).map { i -> p.cyc(i).let { if (i % 7 == 1) it.copy(decision = "keep") else if (i % 9 == 4) it.copy(decision = "reject") else it } }
        val album = Album(SmartGroup("m1", GroupKind.MONTH, photos, "March 2026", "March 2026"), "March 2026", "March 2026, 30 photos", "1 - 31 Mar 2026 · 30 photos", photos.take(4), 2026, false)
        // Only what is on screen: the thumbnail cache holds a dozen or so sample photos.
        reprime(if (scrollDp > 0f) photos.drop(9).take(15) else photos.take(15))
        shellShot(name, 0, scrollDp) { pad -> AlbumScreen(album, pad, {}, {}, {}) }
    }

    @Test fun glassAlbumLight() = albumShot("album-light")

    @Test @Config(qualifiers = "+night") fun glassAlbumDark() = albumShot("album-dark")

    @Test fun glassAlbumLightScrolled() = albumShot("album-light-scrolled", 400f)

    private fun foldersShot(name: String) {
        val state = fixture()
        val p = state.albums.flatMap { it.photos }
        val folders =
            listOf(
                FolderInfo("1", "Camera", "DCIM/Camera", 4_212, listOf(p.cyc(0)), true),
                FolderInfo("2", "Leh trip", "Pictures/Leh trip", 312, listOf(p.cyc(4)), true),
                FolderInfo("3", "WhatsApp Images", "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images", 9_120, listOf(p.cyc(8)), false),
                FolderInfo("4", "Screenshots", "Pictures/Screenshots", 1_044, listOf(p.cyc(12)), false),
                FolderInfo("5", "Download", "Download", 88, listOf(p.cyc(16)), false),
            )
        reprime(folders.flatMap { it.covers })
        pushedShot(name) { pad -> FoldersScreen(folders, pad, {}) { _, _ -> } }
    }

    @Test fun glassFoldersLight() = foldersShot("folders-light")

    @Test @Config(qualifiers = "+night") fun glassFoldersDark() = foldersShot("folders-dark")

    private fun searchShot(name: String) {
        val state = fixture()
        // Place tiles read 384px covers. Priming every photo at all eight sizes overflowed the test's
        // thumbnail cache (each size counts the bitmap again), so older places rendered as empty
        // squares: prime every photo at the cover size only, then the faces at every size.
        state.albums.flatMap { it.photos }.forEach { p -> bitmaps[p.uri]?.let { Images.prime(p, it, listOf(384)) } }
        reprime(state.people.mapNotNull { it.cover })
        // Towns that belong to each photo's own trip (the old fixture named Ladakh photos "Luxor").
        val town = mapOf("ladakh" to listOf("Leh", "Nubra"), "egypt" to listOf("Luxor", "Cairo"), "jordan" to listOf("Petra", "Amman"))
        pushedShot(name) { pad -> SearchScreen(state, pad, {}, { p -> town.getValue(p.name.substringBefore('_'))[(p.id % 2).toInt()] }, { emptyList() }, {}, {}, { _, _ -> }) }
    }

    @Test fun glassSearchLight() = searchShot("search-light")

    @Test @Config(qualifiers = "+night") fun glassSearchDark() = searchShot("search-dark")

    private fun viewerShot(name: String, decision: String = "keep") {
        val state = fixture()
        val photos = state.albums.first().photos.mapIndexed { i, p -> if (i == 2) p.copy(decision = decision) else p }
        reprime(photos)
        shot(name) { Viewer(photos, 2, {}) { _, _ -> } }
    }

    @Test fun glassViewerLight() = viewerShot("viewer-light")

    /** What was measured in a photo, over the viewer. */
    @Test
    fun photoCheck() {
        val photos = fixture().albums.first().photos
        reprime(photos)
        val notes = listOf(LookNote("Type", "Portrait", null), LookNote("Focus", "Face is blurred. Background is sharp.", false), LookNote("Light", "About 2 stops too dark", false), LookNote("Eyes", "Open", true), LookNote("Horizon", "Level", true))
        shot("viewer-check-button") { Viewer(photos, 2, {}, { notes }) { _, _ -> } }
        compose.onNodeWithContentDescription("Photo check").performClick()
        repeat(10) { compose.mainClock.advanceTimeBy(100) }
        compose.onNodeWithText("Face is blurred. Background is sharp.").assertExists()
    }

    @Test fun photoCheckRows() = shot("viewer-check-rows") { app.selects.mobile.ui.NoteRows(listOf(LookNote("Type", "Portrait", null), LookNote("Focus", "Face is blurred. Background is sharp.", false), LookNote("Light", "About 2 stops too dark", false), LookNote("Eyes", "Open", true), LookNote("Horizon", "Level", true))) }

    @Test @Config(qualifiers = "+night") fun glassViewerDark() = viewerShot("viewer-dark", "unreviewed")

    /** Settings and Models read the model list through WorkManager, which tests start by hand. */
    private fun workManager() {
        val context = compose.activity.applicationContext
        runCatching { androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build()) }
    }

    private fun settingsShot(name: String, scrollDp: Float = 0f) {
        workManager()
        val state = fixture().copy(homeTowns = listOf(HomeTown("Mumbai", 19.07, 72.87), HomeTown("Pune", 18.52, 73.85)))
        pushedShot(name, scrollDp) { pad -> SettingsScreen(state, pad, {}, {}, {}, {}, {}, teach = {}) }
    }

    @Test fun glassSettingsLight() = settingsShot("settings-light")

    @Test @Config(qualifiers = "+night") fun glassSettingsDark() = settingsShot("settings-dark")

    @Test fun glassSettingsLightScrolled() = settingsShot("settings-light-scrolled", 500f)

    private fun jobsShot(name: String, now: Jobs.Now) = pushedShot(name) { pad -> app.selects.mobile.ui.JobsScreen(now, pad, {}, {}, {}) }

    private fun jobs(vararg infos: Pair<String, androidx.work.WorkInfo.State>, steps: Map<String, Jobs.Step> = emptyMap(), paused: Boolean = false): Jobs.Now {
        fun id(key: String) = java.util.UUID.nameUUIDFromBytes(key.toByteArray())
        val charger = androidx.work.Constraints.Builder().setRequiresCharging(true).build()
        return Jobs.now(infos.map { Jobs.Info(it.first, id(it.first), it.second, charger) }, steps.mapKeys { id(it.key) }, Jobs.Phone(false, false, true, 34.6f), paused) { key -> if (key in setOf("scan", "analysis", "text", "videos")) System.currentTimeMillis() - key.length * 9_000_000L else 0 }
    }

    @Test fun jobsWorking() = jobsShot("jobs", jobs("faces" to androidx.work.WorkInfo.State.RUNNING, "looks" to androidx.work.WorkInfo.State.ENQUEUED, steps = mapOf("faces" to Jobs.Step(1240, 2786, false))))

    @Test @Config(qualifiers = "+night") fun jobsPausedDark() = jobsShot("jobs-paused-dark", jobs(paused = true))

    private fun homeTownsShot(name: String) {
        val state = fixture().copy(homeTowns = listOf(HomeTown("Mumbai", 19.07, 72.87), HomeTown("Pune", 18.52, 73.85)), detectedHome = "Bengaluru")
        pushedShot(name) { pad -> HomeTownsScreen(state, pad, {}, { emptyList() }, { it.toString() }, {}, {}) }
    }

    @Test fun glassHomeTownsLight() = homeTownsShot("home-towns-light")

    @Test @Config(qualifiers = "+night") fun glassHomeTownsDark() = homeTownsShot("home-towns-dark")

    @Test fun glassModelsLight() {
        fixture()
        workManager()
        pushedShot("models-light") { pad -> ModelsScreen(pad, {}) }
    }

    @Test @Config(qualifiers = "+night") fun glassModelsDark() {
        fixture()
        workManager()
        pushedShot("models-dark") { pad -> ModelsScreen(pad, {}) }
    }

    @Test fun glassOnboardingLight() {
        fixture()
        shot("onboarding-light") { Onboarding(OnboardingStep.Ask, {}, {}) }
    }

    @Test @Config(qualifiers = "+night") fun glassOnboardingDark() {
        fixture()
        shot("onboarding-dark") { Onboarding(OnboardingStep.Ask, {}, {}) }
    }

    @Test fun glassOnboardingSettingsLight() {
        fixture()
        shot("onboarding-settings-light") { Onboarding(OnboardingStep.Settings, {}, {}) }
    }

    @Test @Config(qualifiers = "+night") fun glassOnboardingSettingsDark() {
        fixture()
        shot("onboarding-settings-dark") { Onboarding(OnboardingStep.Settings, {}, {}) }
    }

    // ---- Stacks with keep-the-best, and swapping a story frame (Dec 2026) -----------------------

    /** Six bursts of 3 to 5 takes, seconds apart, as Clean up finds them. */
    private fun burstGroups(): List<CleanupGroup> {
        val p = fixture().albums.flatMap { it.photos }
        var n = 0
        return (0 until 6).map { b ->
            val size = 3 + b % 3
            val start = 1_743_400_000_000L + b * 3_600_000L
            val takes = (0 until size).map { k -> p.cyc(n++).copy(taken = start + k * 2_100L, detail = 0.02 - k * 0.002, burstBest = k == 0 && b % 2 == 0, score = 80 - k * 5, bytes = 4_200_000L + k * 300_000L) }
            CleanupGroup(Cleanup.SIMILAR, takes[0], takes.drop(1), takes.drop(1).associate { it.id to Cleanup.retakeWhy(takes[0], it) })
        }
    }

    /** A trip's extra takes, each stacked behind the Best photo it repeats. */
    private fun extraTakes(): List<CleanupGroup> {
        val p = fixture().albums.first { it.title == "Ladakh" }.photos
        val best = listOf(p[0], p[4], p[8], p[11])
        val repeats = mapOf(p[1] to best[0], p[2] to best[0], p[3] to best[0], p[5] to best[1], p[6] to best[1], p[9] to best[2], p[10] to best[2], p[12] to best[3], p[13] to best[3])
        val extras = repeats.keys.map { it.copy(bytes = 3_800_000) }
        return listOf(CleanupGroup(StoryBudget.kind("trip:ladakh", "Ladakh"), null, extras, extras.associate { it.id to "Repeats a Best photo, 2 min apart" }, extras.associate { e -> e.id to repeats.entries.first { it.key.id == e.id }.value }))
    }

    private val stackPlace: (Photo) -> String? = { "Leh" }

    private fun stacksPage(name: String, groups: List<CleanupGroup>, kind: String, start: String = StacksView.GRID, walkFrom: Int = 0) {
        // Every take, then the tops last, so the small thumbnail cache keeps what the grid shows.
        reprime(groups.flatMap { it.candidates } + TakeStacks.of(groups).map { it.best })
        pushedShot(name) { pad -> TakeStacksScreen(kind, groups, pad, {}, { _, _ -> }, {}, placeOf = stackPlace, shrink = {}, start = start, walkFrom = walkFrom) }
    }

    @Test fun stacksCleanupLight() = stacksPage("stacks-cleanup-light", burstGroups(), Cleanup.SIMILAR)

    @Test @Config(qualifiers = "+night") fun stacksCleanupDark() = stacksPage("stacks-cleanup-dark", burstGroups(), Cleanup.SIMILAR)

    @Test fun stacksExtrasLight() = extraTakes().let { stacksPage("stacks-extras-light", it, it[0].kind) }

    @Test @Config(qualifiers = "+night") fun stacksExtrasDark() = extraTakes().let { stacksPage("stacks-extras-dark", it, it[0].kind) }

    private fun stackDetail(name: String) {
        val groups = burstGroups()
        val key = TakeStacks.of(groups)[2].key
        stacksPage(name, groups, Cleanup.SIMILAR, start = StacksView.open(key))
    }

    @Test fun stackDetailLight() = stackDetail("stack-detail-light")

    @Test @Config(qualifiers = "+night") fun stackDetailDark() = stackDetail("stack-detail-dark")

    @Test fun stackWalkLight() = stacksPage("stack-walk-light", burstGroups(), Cleanup.SIMILAR, StacksView.WALK, 2)

    @Test @Config(qualifiers = "+night") fun stackWalkDark() = stacksPage("stack-walk-dark", burstGroups(), Cleanup.SIMILAR, StacksView.WALK, 2)

    @Test fun stackWalkEndLight() = stacksPage("stack-walk-end-light", burstGroups(), Cleanup.SIMILAR, StacksView.WALK, 6)

    @Test @Config(qualifiers = "+night") fun stackWalkEndDark() = stacksPage("stack-walk-end-dark", burstGroups(), Cleanup.SIMILAR, StacksView.WALK, 6)

    /** A sheet drawn the way the real one looks (a ModalBottomSheet is its own window). */
    @androidx.compose.runtime.Composable
    private fun FakeSheet(pad: PaddingValues, title: String?, content: @androidx.compose.runtime.Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.32f)))
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
            androidx.compose.foundation.layout.Column(
                androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer, Corners.Sheet)
                    .border(1.dp, Selects.glass.hairline, Corners.Sheet)
                    .padding(top = app.selects.mobile.ui.Space.s, bottom = app.selects.mobile.ui.Space.m + pad.calculateBottomPadding())
            ) {
                androidx.compose.foundation.layout.Box(
                    androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.CenterHorizontally).padding(bottom = app.selects.mobile.ui.Space.xs).size(36.dp, 4.dp)
                        .background(androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), Corners.Pill)
                )
                if (title != null)
                    androidx.compose.material3.Text(
                        title,
                        style = Selects.type.titleLarge,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
                        modifier = androidx.compose.ui.Modifier.padding(start = app.selects.mobile.ui.Space.Gutter, end = app.selects.mobile.ui.Space.Gutter, top = app.selects.mobile.ui.Space.xs, bottom = app.selects.mobile.ui.Space.xs),
                    )
                content()
            }
        }
    }

    private fun stacksConfirm(name: String) {
        val groups = burstGroups()
        val going = TakeStacks.clearing(TakeStacks.of(groups))
        reprime(groups.flatMap { it.candidates } + TakeStacks.of(groups).map { it.best })
        pushedShot(name) { pad ->
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                TakeStacksScreen(Cleanup.SIMILAR, groups, pad, {}, { _, _ -> }, {}, placeOf = stackPlace)
                FakeSheet(pad, null) { RegretCheck(going, going.size, emptyList(), going.map { it.id }.toSet(), {}, { _, _ -> }, {}, {}) }
            }
        }
    }

    @Test fun stacksConfirmLight() = stacksConfirm("stacks-confirm-light")

    @Test @Config(qualifiers = "+night") fun stacksConfirmDark() = stacksConfirm("stacks-confirm-dark")

    private fun storySwap(name: String) {
        val (album, cull, people) = shareTrip()
        val all = album.photos
        // Takes a few seconds after the first frame, so "Same moment" has something in it.
        // Two or three photos a day (not one every 7 h), and two takes a few seconds after the first.
        val photos = all.mapIndexed { i, p -> if (i in 1..2) p.copy(taken = all[0].taken + i * 2_000L, visualHash = all[0].visualHash, visual = all[0].visual) else p.copy(taken = all[0].taken + (i / 3) * 86_400_000L + (i % 3) * 3_600_000L) }
        val trip = album.copy(group = album.group.copy(photos = photos))
        val story = StoryPicker.pick(photos, 10, cull.signals, cull.verdicts, { selectionPlace(it, all) }, photos.minOf { it.taken })
        // The frame with the most to offer, so the sheet shows its tiers.
        val (current, sections) =
            story.map { f -> f.photo to StoryAlternatives.find(f.photo, story.map { it.photo }, photos, cull.signals, cull.verdicts, cull.stacks, { selectionPlace(it, all) }) }
                .maxBy { (_, s) -> s.size * 100 + s.sumOf { it.photos.size } }
        reprime(photos)
        pushedShot(name) { pad ->
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                StoryScreen(trip, cull, pad, { selectionPlace(it, all) }, {}, people = people, meId = 1L) { _, _ -> }
                FakeSheet(pad, "Swap this photo") { SwapSheet(current, sections, {}, {}, {}) }
            }
        }
    }

    @Test fun storySwapLight() = storySwap("story-swap-light")

    @Test @Config(qualifiers = "+night") fun storySwapDark() = storySwap("story-swap-dark")

    // ---- The website's pictures, from public-domain photos in SELECTS_SITE -------------------------

    private class Site(val state: UiState, val place: (Photo) -> String)

    private fun site(): Site {
        val dir = System.getenv("SELECTS_SITE")?.let(::File)
        assumeTrue(dir?.isDirectory == true)
        val names = HashMap<Long, String>()
        val culls = HashMap<String, TripCull>()
        fun trip(key: String, title: String, dates: String, year: Int, start: LocalDateTime, vararg spots: Triple<String, Double, Double>): Album {
            val files = dir!!.listFiles { f -> f.name.startsWith(key) && f.name.endsWith(".jpg") }!!.sortedBy { it.name }
            val best =
                files.mapIndexed { i, f ->
                    val bitmap = BitmapFactory.decodeFile(f.path)
                    val spot = spots[i % spots.size]
                    Photo(
                        id = (key.hashCode().toLong() and 0xffff) * 1000 + i, uri = "content://site/${f.name}", name = f.name, status = "ready", preview = null, score = 80,
                        reason = null, decision = "unreviewed", error = null, taken = start.plusHours(i * 9L).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                        album = "Camera", albumId = "camera", bytes = 3_000_000, latitude = spot.second, longitude = spot.third, source = "gallery", aspect = bitmap.width.toDouble() / bitmap.height,
                    ).also {
                        bitmaps[it.uri] = bitmap.asImageBitmap()
                        names[it.id] = spot.first
                    }
                }
            // A real trip has hundreds of photos: the samples again, as the ones that were only kept.
            val rest = (0 until 90 + (title.length * 37) % 160).map { i -> best[i % best.size].let { it.copy(id = it.id + 100_000L * (i + 1)) } }
            rest.forEachIndexed { i, p -> names[p.id] = names.getValue(best[i % best.size].id) }
            val photos = best + rest
            val album = Album(SmartGroup("trip:$key", GroupKind.TRIP, photos, dates, dates, title), title, dates, dates, photos.take(4), year, false)
            culls[album.key] = TripCull(best.map { Verdict(it, Pile.BEST, "One of the best of this trip") } + rest.map { Verdict(it, Pile.KEPT, "Kept") })
            return album
        }
        fun journey(title: String, dates: String, year: Int, vararg stops: Album): Album {
            val photos = stops.flatMap { it.photos }.sortedBy { it.taken }
            val group = SmartGroup("journey:$title", GroupKind.JOURNEY, photos, dates, dates, title, stops.map { it.key }, "${stops.size} countries")
            return Album(group, title, "$dates \u00b7 ${stops.size} countries", dates, photos.take(4), year, false).also { a -> culls[a.key] = TripCull(photos.map { Verdict(it, Pile.BEST, "One of the best of this trip") }) }
        }
        val jordan = trip("jordan", "Jordan", "14\u201319 Nov", 2025, LocalDateTime.of(2025, 11, 14, 9, 0), Triple("Petra", 30.33, 35.44), Triple("Wadi Rum", 29.58, 35.42), Triple("Petra", 30.33, 35.44), Triple("Wadi Rum", 29.58, 35.42))
        val egypt = trip("egypt", "Egypt", "20\u201327 Nov", 2025, LocalDateTime.of(2025, 11, 20, 9, 0), Triple("Giza", 29.98, 31.13), Triple("Luxor", 25.70, 32.64), Triple("Luxor", 25.70, 32.64), Triple("Giza", 29.98, 31.13), Triple("Aswan", 24.09, 32.90))
        val japan = trip("japan", "Japan", "2\u20139 Apr", 2026, LocalDateTime.of(2026, 4, 2, 9, 0), Triple("Kyoto", 34.97, 135.77), Triple("Kyoto", 34.97, 135.77), Triple("Fujinomiya", 35.22, 138.62))
        val portugal = trip("portugal", "Portugal", "3\u20138 May", 2025, LocalDateTime.of(2025, 5, 3, 9, 0), Triple("Lisbon", 38.71, -9.14), Triple("Porto", 41.14, -8.61), Triple("Porto", 41.14, -8.61))
        val spain = trip("spain", "Spain", "9\u201314 May", 2025, LocalDateTime.of(2025, 5, 9, 9, 0), Triple("Granada", 37.18, -3.59), Triple("Barcelona", 41.40, 2.17), Triple("Granada", 37.18, -3.59))
        val france = trip("france", "France", "15\u201318 May", 2025, LocalDateTime.of(2025, 5, 15, 9, 0), Triple("Paris", 48.86, 2.29))
        val ladakh = trip("ladakh", "Ladakh", "6\u201312 Sep", 2024, LocalDateTime.of(2024, 9, 6, 9, 0), Triple("Leh", 34.16, 77.58))
        val east = journey("Middle East", "14\u201327 Nov", 2025, jordan, egypt)
        val europe = journey("Western Europe", "3\u201318 May", 2025, portugal, spain, france)
        val albums = listOf(japan, east, jordan, egypt, europe, portugal, spain, france, ladakh)
        return Site(UiState(loaded = true, hasAccess = true, fullAccess = true, locationAccess = true, albums = albums, culls = culls, cleanupReady = true, peopleLoaded = true), { names[it.id].orEmpty() })
    }

    /** Each size at its real pixels, so a screen's worth of photos fits the test's small cache. */
    private fun primeScaled(photos: List<Photo>, sizes: List<Int>) =
        photos.distinctBy { it.uri }.forEach { p ->
            val full = bitmaps.getValue(p.uri).asAndroidBitmap()
            sizes.forEach { size ->
                val k = minOf(1f, size * 1.2f / maxOf(full.width, full.height))
                val scaled = Bitmap.createScaledBitmap(full, (full.width * k).toInt(), (full.height * k).toInt(), true)
                Images.prime(p, scaled.asImageBitmap(), listOf(size))
            }
        }

    private fun Site.trips() = state.albums.filter { it.group.kind == GroupKind.TRIP }

    private fun siteHome(name: String, map: Boolean, scrollDp: Float = 0f) {
        val site = site()
        primeScaled(site.trips().map { it.photos.first() }, listOf(192, 384, 512, 720))
        val world = WorldMap.read(java.util.zip.GZIPInputStream(File("src/main/assets/map.bin").inputStream()))
        shellShot(name, 0, scrollDp) { pad -> AlbumsScreen(site.state, pad, {}, {}, {}, {}, {}, {}, startOnMap = map, worldMap = world) }
    }

    @Test @Config(qualifiers = "+night") fun siteTrips() = siteHome("site-trips", false)

    /** Every journey folded into one card, with photos of very different places. */
    @Test @Config(qualifiers = "+night")
    fun siteFolded() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        AppSettings.setFoldedJourneys(context, site().state.albums.filter { it.group.kind == GroupKind.JOURNEY }.map { it.key }.toSet())
        siteHome("site-folded", false)
    }

    @Test @Config(qualifiers = "+night") fun siteMap() = siteHome("site-map", true)

    @Test @Config(qualifiers = "+night") fun siteTrip() {
        val site = site()
        val jordan = site.trips().first { it.title == "Jordan" }
        primeScaled(jordan.photos, listOf(320, 384, 512))
        primeScaled(jordan.photos.take(1), listOf(1024))
        shellShot("site-trip", 0) { pad -> TripScreen(jordan, site.state.culls[jordan.key], pad, site.place, {}, { _, _ -> }, {}, {}, {}, {}) }
    }

    @Test @Config(qualifiers = "+night") fun siteStory() {
        val site = site()
        // The whole Middle East trip, without the repeated samples, so every frame is a different photo.
        val trip = site.state.albums.first { it.title == "Middle East" }
        val best = trip.photos.distinctBy { it.uri }
        primeScaled(best, listOf(192, 384, 512))
        val cull = TripCull(best.map { Verdict(it, Pile.BEST, "One of the best of this trip") })
        pushedShot("site-story") { pad -> StoryScreen(trip.copy(group = trip.group.copy(photos = best)), cull, pad, site.place, {}) { _, _ -> } }
    }

    private fun siteClips(photos: List<Photo>) =
        (0 until 5).map { i -> photos[i * 2 + 1].let { Video(9000L + i, it.uri, "VID_$i.mp4", 1, (9L + i * 7) * 1000, 3840, 2160, it.taken + 60_000, "Camera", "DCIM/Camera/") } }

    private fun siteMade(name: String, format: InstaFormat) {
        val site = site()
        val trip = site.state.albums.first { it.title == "Middle East" }
        val best = trip.photos.distinctBy { it.uri }
        primeScaled(best, listOf(192, 256, 384, 512))
        val cull = TripCull(best.map { Verdict(it, Pile.BEST, "One of the best of this trip") })
        pushedShot(name) { pad ->
            StoryScreen(trip.copy(group = trip.group.copy(photos = best)), cull, pad, site.place, {}, videos = siteClips(best), startFormat = format) { _, _ -> }
        }
    }

    @Test @Config(qualifiers = "+night") fun sitePost() = siteMade("site-post", InstaFormat.FEED)

    @Test @Config(qualifiers = "+night") fun siteReel() = siteMade("site-reel", InstaFormat.REEL)

    @Test @Config(qualifiers = "+night") fun siteCleanup() {
        val site = site()
        val p = site.trips().flatMap { it.photos.take(3) }.distinctBy { it.uri }
        val videos = (0 until 6).map { i -> Video(9000L + i, p[i].uri, "VID_$i.mp4", (400L + i * 90) * 1024 * 1024, (40L + i * 30) * 1000, 3840, 2160, p[i].taken, "Camera", "DCIM/Camera/") }
        fun many(from: Int, n: Int) = (0 until n).map { i -> p[(from + i % 4) % p.size].let { it.copy(id = it.id + 900_000_000L + from * 1000L + i, bytes = 4_200_000) } }
        val groups =
            listOf(
                CleanupGroup(Cleanup.SIMILAR, p[0], many(0, 128)),
                CleanupGroup(Cleanup.EXACT, p[4], many(4, 86)),
                CleanupGroup(Cleanup.LOW_DETAIL, null, many(8, 41)),
                CleanupGroup(Cleanup.RESAVED, p[12], many(12, 37)),
            )
        val state = site.state.copy(albumCleanup = groups, space = Space(loaded = true, bigVideos = videos), totals = Saved.Totals(3_900_000_000, 812))
        primeScaled(p, listOf(192, 240, 256, 320, 384))
        shellShot("site-cleanup", 2) { pad -> CleanupScreen(state, pad, {}, {}, {}, openKind = { _, _ -> }) }
    }
}
