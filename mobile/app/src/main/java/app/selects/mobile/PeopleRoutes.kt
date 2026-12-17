package app.selects.mobile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import app.selects.mobile.ui.*

/** A person and what is opened from People: photos without people, naming faces, flipbooks. */
@Composable
internal fun Screens.PeopleRoute(current: Route) {
    when (current) {
        is Route.Person -> {
            WithPerson(current.id) { card ->
                val photos = remember(card, state.albums) { model.photosOf(card.person.id) }
                val only = remember(card, state.albums) { model.onlyPhotosOf(card.person.id).size }
                PersonScreen(
                    card,
                    state,
                    insets,
                    photos,
                    back = nav::pop,
                    open = { list, index -> nav.openPhotos(list, index) },
                    rename = { model.renamePerson(card.person.id, it) },
                    setMe = { model.setMe(card.person.id) },
                    merge = { other ->
                        model.mergePeople(other, card.person.id)
                        nav.pop()
                    },
                    hide = {
                        model.hidePerson(card.person.id)
                        nav.pop()
                    },
                    show = { model.showPerson(card.person.id) },
                    mark = { kind ->
                        model.markPerson(card.person.id, kind)
                        nav.pop()
                    },
                    only = only,
                    openOnly = { nav.push(Route.OnlyThem(card.person.id)) },
                    together = remember(card, state.meId, state.albums) { model.together(card.person.id, state.meId.takeIf { state.meConfirmed }, photos) },
                    best = { list, both -> model.bestOf(list, setOfNotNull(card.person.id, state.meId.takeIf { both })) },
                    setCover = { model.setCover(card.person.id, it) },
                    openFlipbook = { nav.push(Route.Flipbook(card.person.id)) },
                )
            }
        }
        Route.Without ->
            WithoutScreen(
                state.people,
                state.meId.takeIf { state.meConfirmed },
                insets,
                nav::pop,
                find = model::withoutPeople,
                saved = model::savedWithout,
                open = { list, index -> nav.openPhotos(list, index) },
                trash = { list -> launchers.launchTrash { model.trashPhotosRequest(list, suggested = true) } },
                version = state.galleryCount to state.people,
            )
        Route.Who -> {
            LaunchedEffect(state.people, state.galleryCount) { if (state.guesses == null) model.findGuesses() }
            IsThisScreen(state.guesses, state.meId.takeIf { state.meConfirmed }, insets, nav::pop, model.isThisAnswers, model::doneNaming)
        }
        is Route.Flipbook -> {
            WithPerson(current.id) { card -> FlipbookScreen(card.person.name.takeIf { card.person.id != state.meId || !state.meConfirmed }, insets, nav::pop, load = { model.flipbook(card.person.id) }, out = remember { model.leftOut(card.person.id) }, keepOut = { model.leaveOut(card.person.id, it) }) }
        }
        is Route.OnlyThem -> {
            WithPerson(current.id) { card ->
                val photos = remember(card, state.albums) { model.onlyPhotosOf(card.person.id) }
                OnlyThemScreen(
                    card,
                    photos,
                    insets,
                    back = nav::pop,
                    open = { list, index -> nav.openPhotos(list, index) },
                    trash = { list -> launchers.launchTrash { model.trashPhotosRequest(list) } },
                )
            }
        }
        else -> Unit
    }
}
