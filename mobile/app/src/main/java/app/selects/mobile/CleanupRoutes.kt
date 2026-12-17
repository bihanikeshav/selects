package app.selects.mobile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.selects.mobile.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.media.PhotoShrink
import app.selects.mobile.cleanup.Cleanup
import app.selects.mobile.cleanup.CleanupGroup
import app.selects.mobile.trips.ByTrip
import app.selects.mobile.library.CleanupScope
import app.selects.mobile.library.signalsOf

/** A Clean up pile, a Free up space page, or Google Photos. */
@Composable
internal fun Screens.CleanupRoute(current: Route) {
    val context = LocalContext.current
    when (current) {
        is Route.CleanKind -> {
            val trips = rememberTrips()
            val cleanupScope = if (current.deep) CleanupScope.DEEP else CleanupScope.ALBUMS
            val strangers = current.kind == Cleanup.STRANGERS
            CleanKindScreen(
                current.kind,
                if (strangers) listOf(CleanupGroup(current.kind, null, state.strangerPhotos))
                else if (current.deep) state.deepCleanup + state.storyPiles
                else state.albumCleanup + state.storyPiles,
                insets,
                back = nav::pop,
                open = { photos, index -> nav.openPhotos(photos, index) },
                clear = { selected ->
                    launchers.launchTrash {
                        if (strangers) model.trashPhotosRequest(state.strangerPhotos.filter { it.id in selected }, suggested = true)
                        else model.trashRequest(selected, cleanupScope)
                    }
                },
                likeThis = if (strangers) null else model::photosLike,
                spare = if (strangers) null else { example, ids -> model.spare(current.kind, example, ids) },
                // Face, eye and aesthetic readings from the trips, for the reasons and regret check.
                signals = remember(state.culls) { { id -> state.culls.signalsOf(id) } },
                protect = if (strangers) null else { photo, on -> model.protectPhoto(photo, on) },
                placeOf = model::placeOf,
                shrink = if (PhotoShrink.possible) ({ photos -> model.shrinkPhotos(photos) }) else null,
                trips = trips,
            )
        }
        is Route.Space -> {
            val trips = rememberTrips()
            when (current.kind) {
                SPACE_VIDEOS -> BigVideosScreen(state.space.videos, insets, nav::pop, trips, state.space.keptOriginals, model::shrinkVideos)
                SPACE_CLEARED ->
                    ClearedScreen(
                        state.space.cleared,
                        insets,
                        nav::pop,
                        deleteForGood = { items -> model.deleteForGoodRequest(items)?.let { launchers.deleteForGood.launch(it) } },
                        restore = { items -> model.restoreRequest(items)?.let { launchers.restore.launch(it) } },
                        trips = trips,
                    )
                SPACE_JOBS -> {
                    val jobs by watchJobs()
                    JobsScreen(jobs, insets, nav::pop, model::pause, model::resume)
                }
                SPACE_CRASHES -> {
                    val crashes by produceState<List<LastCrash.Entry>?>(null) { value = withContext(Dispatchers.IO) { LastCrash.entries(context) } }
                    CrashLogScreen(crashes, insets, nav::pop)
                }
                SPACE_TOTALS -> {
                    LaunchedEffect(Unit) { model.readTotals() }
                    TotalsScreen(state, insets, nav::pop)
                }
                SPACE_LONG -> LongVideosScreen(state.space.longVideos, insets, nav::pop, model::findMoment, trips, model::keepPart)
                SPACE_REPLACED ->
                    ReplacedScreen(state.space.replaced, insets, nav::pop, trips, keep = { chosen -> scope.launch { model.keepOriginals(chosen)?.let { launchers.dropCopies.launch(it) } } }) { chosen ->
                        launchers.launchTrash { model.trashReplacedRequest(chosen) }
                    }
                SPACE_PROTECTED ->
                    ProtectedScreen(state.space.protectedPhotos, insets, nav::pop, open = { photos, index -> nav.openPhotos(photos, index) }, unprotect = model::unprotect)
                else -> {
                    val copies = current.kind == SPACE_RAW_COPIES
                    RawScreen(
                        copies,
                        if (copies) state.space.rawCopies else state.space.oldRaws,
                        insets,
                        nav::pop,
                        open = { photos, index -> nav.openPhotos(photos, index) },
                        trips = trips,
                    ) { chosen ->
                        if (copies) launchers.launchTrash { model.trashRawsRequest(chosen) } else model.convertRaws(chosen.map { it.id })
                    }
                }
            }
        }
        Route.Google ->
            GooglePhotosScreen(
                state,
                googleUi,
                google,
                insets,
                nav::pop,
                scan = model::readNew,
                poll = { if (!state.paused) model.readNew() },
                loose = model::sortLoose,
                openList = { nav.push(Route.GoogleList(it)) },
                pause = model::pause,
                resume = model::resume,
                finish = { scope.launch { google.finish()?.let { askGoogle(it) } } },
                askVideos = { launchers.videoAccess.launch(MediaAccess.videoPermissions()) },
            )
        is Route.GoogleList ->
            GoogleListScreen(current.kind, googleUi, google, insets, nav::pop, loose = model::sortLoose, state = state) { photos, index -> nav.openPhotos(photos, index) }
        else -> Unit
    }
}

/** Trips by their dates, for the lists that show which trip a photo is from. */
@Composable
private fun Screens.rememberTrips() = remember(state.albums) { ByTrip.spans(state.albums) }
