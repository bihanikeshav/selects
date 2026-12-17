package app.selects.mobile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.selects.mobile.faces.Person as FacePerson
import app.selects.mobile.ui.*
import kotlinx.coroutines.launch
import app.selects.mobile.db.Photo
import app.selects.mobile.media.PhotoShrink
import app.selects.mobile.cull.Pile
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.story.ShareSets
import app.selects.mobile.story.StoryBudget
import app.selects.mobile.library.StrayCard

/** A trip or album, and the screens opened from it: review, bursts, story, taste, friends. */
@Composable
internal fun Screens.TripRoute(current: Route) {
    when (current) {
        is Route.Album -> {
            WithAlbum(current.key) { album ->
                if (album.group.kind == GroupKind.JOURNEY)
                    JourneyScreen(
                        album,
                        state.culls[album.key],
                        album.group.chapters.mapNotNull { key -> state.albums.firstOrNull { it.key == key } },
                        state,
                        insets,
                        placeOf = model::placeOf,
                        back = nav::pop,
                        open = { photos, index -> nav.openPhotos(photos, index) },
                        // A chapter opens on top of the journey, so back returns to it.
                        openChapter = { nav.push(Route.Album(it.key)) },
                        story = { nav.push(Route.Story(album.key)) },
                        rename = { model.rename(album.key, it) },
                        removeFromBest = { model.removeFromBest(it) },
                    )
                else if (album.group.kind == GroupKind.TRIP) {
                    // Photos that repeat one of the trip's best, offered from its page.
                    val extras = state.storyPiles.firstOrNull { StoryBudget.key(it.kind) == album.key }
                    TripScreen(
                        album,
                        state.culls[album.key],
                        insets,
                        savedCover = coverOf(album, state),
                        placeOf = model::placeOf,
                        back = nav::pop,
                        open = { photos, index -> nav.openPhotos(photos, index) },
                        review = { nav.push(Route.Review(album.key)) },
                        story = { nav.push(Route.Story(album.key)) },
                        openRejected = { nav.push(Route.Rejected(album.key)) },
                        openBurst = { nav.push(Route.Burst(album.key, it)) },
                        rename = { model.rename(album.key, it) },
                        extras = extras?.candidates.orEmpty(),
                        openExtras = { extras?.let { nav.push(Route.CleanKind(it.kind, false)) } },
                        addToBest = { model.addToBest(it) },
                        removeFromBest = { model.removeFromBest(it) },
                        teach = { nav.push(Route.Taste(album.key)) },
                        carousel = { nav.push(Route.Carousel(album.key)) },
                        friends = { nav.push(Route.Friends(album.key)) },
                    )
                } else
                    AlbumScreen(
                        album,
                        insets,
                        back = nav::pop,
                        open = { nav.push(Route.Viewer(album.key, it)) },
                        rename = { model.rename(album.key, it) },
                    )
            }
        }
        is Route.Review -> {
            WithAlbum(current.key) { album -> ReviewScreen(album, state.culls[album.key], insets, nav::pop, model::decide) }
        }
        is Route.Burst -> {
            // The list is fixed while choosing, so decisions do not reshuffle it.
            val stacks = remember(current.key) { state.culls[current.key]?.stacks.orEmpty() }
            WithAlbum(current.key) { album -> BurstScreen(album, stacks, current.index, insets, nav::pop, model::keepOnly, model::keepAll, state.culls[current.key]?.signals.orEmpty(), if (PhotoShrink.possible) ({ photos -> model.shrinkPhotos(photos) }) else null) }
        }
        is Route.Rejected -> {
            WithAlbum(current.key) { album ->
                RejectedScreen(
                    album,
                    state.culls[album.key],
                    insets,
                    back = nav::pop,
                    open = { photos, index -> nav.openPhotos(photos, index) },
                    keep = { model.decide(it, "keep") },
                    trash = { photos -> launchers.launchTrash { model.trashPhotosRequest(photos) } },
                )
            }
        }
        is Route.Story -> {
            WithAlbum(current.key) { album ->
                StoryScreen(album, state.culls[album.key], insets, model::placeOf, nav::pop, people = state.people, meId = state.meId) { photos, index ->
                    nav.openPhotos(photos, index)
                }
            }
        }
        is Route.Taste ->
            TasteSession(
                insets,
                nav::pop,
                load = { model.tasteRounds(current.key.ifEmpty { null }) },
                finish = { answers -> model.teach(current.key.ifEmpty { null }, answers) },
                keep = { answers -> model.teachLater(current.key.ifEmpty { null }, answers) },
                putBack = model::putBackTaste,
                open = { photos, index -> nav.openPhotos(photos, index) },
            )
        Route.Liked -> {
            var liked by remember { mutableStateOf<List<Photo>?>(null) }
            LaunchedEffect(Unit) { liked = model.likedPhotos() }
            fun change(what: suspend () -> Unit) {
                scope.launch {
                    what()
                    liked = model.likedPhotos()
                }
            }
            LikedScreen(
                liked,
                insets,
                nav::pop,
                open = { photos, index -> nav.openPhotos(photos, index) },
                remove = { ids -> change { model.unlike(ids) } },
                undo = if (liked != null && model.canUndoTaste) ({ change { model.undoTaste() } }) else null,
                clear = { change { model.clearTaste() } },
                teach = { nav.push(Route.Taste("")) },
            )
        }
        is Route.Carousel -> {
            WithAlbum(current.key) { album ->
                CarouselScreen(album, state.culls[album.key], insets, model::placeOf, nav::pop) { photos, index -> nav.openPhotos(photos, index) }
            }
        }
        is Route.Friends -> {
            val bundles = remember(state.culls, state.people) { state.culls[current.key]?.let { ShareSets.friends(it, state.people, state.meId) }.orEmpty() }
            WithAlbum(current.key) { album ->
                var strays by remember(current.key) { mutableStateOf(emptyList<StrayCard>()) }
                LaunchedEffect(current.key, state.people) {
                    strays = model.straysIn(state.culls[current.key]?.verdicts.orEmpty().filter { it.pile != Pile.REJECTED }.map { it.photo })
                }
                FriendBundlesScreen(
                    album,
                    bundles,
                    insets,
                    nav::pop,
                    strays = strays,
                    people = state.people,
                    meId = state.meId,
                    isThem = { stray, person -> model.mergePeople(person, stray) },
                    isNobody = { model.markPeople(listOf(it), FacePerson.STRANGER) },
                ) {
                    nav.push(Route.Friend(album.key, it.personId))
                }
            }
        }
        is Route.Friend -> {
            val bundle = remember(state.culls, state.people) { state.culls[current.key]?.let { ShareSets.friends(it, state.people, state.meId) }?.firstOrNull { it.personId == current.id } }
            if (bundle == null) LaunchedEffect(Unit) { nav.pop() }
            else FriendBundleScreen(bundle, insets, nav::pop) { photos, index -> nav.openPhotos(photos, index) }
        }
        else -> Unit
    }
}
