package app.selects.mobile.library

import app.selects.mobile.faces.ArtPeople
import app.selects.mobile.faces.Faces
import app.selects.mobile.faces.Person as FacePerson
import app.selects.mobile.ml.Smarts
import app.selects.mobile.ui.PhotoWho
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.selects.mobile.db.Photo
import app.selects.mobile.cull.PeoplePicks
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.story.Flipbook
import app.selects.mobile.AppSettings

private data class LoadedPeople(
    val people: List<PersonCard>,
    val hidden: List<PersonCard>,
    val art: List<PersonCard>,
    val me: Long?,
    val confirmed: Boolean,
)

/**
 * People found in the photos: the list, naming faces, flipbooks and the photos without someone.
 * [catalogNow] is the library as last read; it is empty until then.
 */
internal class PeopleController(core: LibraryCore, private val sorter: TripSorter, private val catalogNow: () -> List<Photo>) : LibraryPart(core) {
    private val catalog: List<Photo>
        get() = catalogNow()

    private val peopleLock = Mutex()
    /**
     * People found so far, biggest first, each with a face to show. Cheap: one small database.
     * Reads the face list. Needs only the cover photos, so it works before the whole library has
     * loaded. The statue suggestions are slower and follow on their own when [art] is set.
     */
    suspend fun loadPeople(art: Boolean = true) = peopleLock.withLock {
        val known = catalog
        val result =
            withContext(Dispatchers.IO) {
                runCatching {
                        val persons = Faces.people(app)
                        val hiddenPersons = Faces.hidden(app)
                        val covers = (persons + hiddenPersons).associate { it.id to Faces.cover(app, it.id) }
                        val byId =
                            if (known.isNotEmpty()) known.associateBy { it.id }
                            else store.photosById(covers.values.mapNotNull { it?.photoId }).associateBy { it.id }
                        fun card(person: app.selects.mobile.faces.Person): PersonCard {
                            val face = covers[person.id]
                            return PersonCard(person, face?.let { byId[it.photoId] }, face)
                        }
                        val people = persons.map(::card)
                        val hidden = hiddenPersons.map(::card)
                        val me = Faces.me(app)
                        LoadedPeople(people, hidden, emptyList(), me?.person?.id, me?.confirmed == true)
                    }
                    .getOrNull()
            }
        if (result == null) {
            mutable.update { it.copy(peopleLoaded = true) }
            return@withLock
        }
        mutable.update {
            it.copy(
                people = result.people,
                hiddenPeople = result.hidden,
                meId = result.me,
                meConfirmed = result.confirmed,
                peopleLoaded = true,
            )
        }
        if (known.isNotEmpty()) {
            val byId = known.associateBy { it.id }
            val strangers = withContext(Dispatchers.IO) { runCatching { core.unprotected(Faces.strangerPhotos(app).mapNotNull(byId::get)) }.getOrDefault(emptyList()) }
            mutable.update { it.copy(strangerPhotos = strangers.sortedByDescending { p -> p.taken }) }
            // Ready before the page is opened.
            if (result.confirmed && result.me != null) withContext(Dispatchers.IO) { runCatching { Faces.without(app, setOf(result.me)) } }
        }
        if (art && known.isNotEmpty()) {
            val hints = withContext(Dispatchers.IO) { runCatching { artPeople(result.people, result.me) }.getOrDefault(emptyList()) }
            mutable.update { it.copy(artHints = hints) }
        }
    }

    /**
     * People whose photos are mostly tagged as statues or art (see [app.selects.mobile.faces.ArtPeople]).
     * Named people, the owner and ones the owner said to keep are never suggested.
     */
    private fun artPeople(people: List<PersonCard>, me: Long?): List<PersonCard> {
        val kept = AppSettings.keptAsPeople(app)
        val candidates = people.filter { !it.person.named && it.person.id != me && it.person.id !in kept }
        if (candidates.isEmpty()) return emptyList()
        val photos = candidates.associate { it.person.id to Faces.photosOf(app, it.person.id) }
        val byId = catalog.associateBy { it.id }
        val tags = Smarts.tags(app, photos.values.flatten().distinct().mapNotNull(byId::get))
        val probabilities =
            photos.mapValues { (_, ids) -> ids.mapNotNull { tags[it]?.get(ArtPeople.TAG) } }
        val flagged = ArtPeople.detect(probabilities).map { it.personId }
        val cards = candidates.associateBy { it.person.id }
        return flagged.mapNotNull(cards::get)
    }

    /** Moves the suggested statues out of People. */
    fun markArt(ids: List<Long>) {
        mutable.update { s -> s.copy(artHints = s.artHints.filterNot { it.person.id in ids }) }
        people { ids.forEach { Faces.setKind(app, it, FacePerson.ART) } }
    }

    /** "These are real people": never suggest them as art again. */
    fun keepAsPeople(ids: List<Long>) {
        mutable.update { s -> s.copy(artHints = s.artHints.filterNot { it.person.id in ids }) }
        AppSettings.setKeptAsPeople(app, AppSettings.keptAsPeople(app) + ids)
    }

    /** Photos where only this person is clearly there, newest first. */
    fun onlyPhotosOf(personId: Long): List<Photo> {
        val byId = catalog.associateBy { it.id }
        return runCatching { Faces.onlyPhotosOf(app, personId) }.getOrDefault(emptyList()).mapNotNull(byId::get).sortedByDescending { it.taken }
    }

    /** Photos of people without any of [chosen], newest first: (surely, perhaps). Photos the owner kept, starred or protected never appear. */
    suspend fun withoutPeople(chosen: Set<Long>): Pair<List<Photo>, List<Photo>> =
        withContext(Dispatchers.IO) { runCatching { shown(Faces.without(app, chosen)) }.getOrDefault(emptyList<Photo>() to emptyList()) }

    /** [withoutPeople] as it was last time. */
    suspend fun savedWithout(chosen: Set<Long>): Pair<List<Photo>, List<Photo>>? =
        withContext(Dispatchers.IO) { runCatching { Faces.savedWithout(app, chosen)?.let(::shown) }.getOrNull() }

    private fun shown(found: app.selects.mobile.faces.Without): Pair<List<Photo>, List<Photo>> {
        val byId = core.unprotected(catalog).associateBy { it.id }
        fun photos(ids: List<Long>) = ids.mapNotNull(byId::get).sortedByDescending { it.taken }
        return photos(found.sure) to photos(found.unsure)
    }

    /** [photos] of the people in [who], best first. */
    suspend fun bestOf(photos: List<Photo>, who: Set<Long>): List<Photo> =
        withContext(Dispatchers.IO) {
            val ids = photos.mapTo(HashSet()) { it.id }
            val signals = HashMap<Long, PhotoSignals>()
            state.value.culls.values.forEach { c -> c.signals.forEach { (id, s) -> if (id in ids) signals[id] = s } }
            runCatching { signals += Smarts.signals(app, photos.filter { it.id !in signals }) }
            val faces = runCatching { Faces.facesIn(app, ids) }.getOrDefault(emptyMap())
            PeoplePicks.best(photos, who, faces, signals)
        }

    /** Photos the owner took out of someone's flipbook. They stay in the library. */
    fun leftOut(personId: Long): Set<Long> = flipbooks.getStringSet("$personId", null).orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() }

    fun leaveOut(personId: Long, photoIds: Set<Long>) = flipbooks.edit().putStringSet("$personId", photoIds.mapTo(HashSet()) { "$it" }).apply()

    private val flipbooks
        get() = app.getSharedPreferences("flipbooks", android.content.Context.MODE_PRIVATE)

    suspend fun flipbook(personId: Long): Flipbook.Book =
        withContext(Dispatchers.IO) {
            val photos = photosOf(personId)
            Flipbook.book(photos, runCatching { Faces.facesIn(app, photos.map { it.id }) }.getOrDefault(emptyMap()), personId)
        }

    fun setCover(personId: Long, photo: Photo) =
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { Faces.setCover(app, personId, photo.id) } }
            loadPeople(art = false)
            message("Cover photo changed")
        }

    /** Faces in [photos] that matched nobody, to ask who they are. */
    suspend fun straysIn(photos: List<Photo>): List<StrayCard> =
        withContext(Dispatchers.IO) {
            val byId = photos.associateBy { it.id }
            runCatching {
                    Faces.strays(app, byId.keys).map { s ->
                        val face = Faces.cover(app, s.person.id)
                        val shots = s.photos.mapNotNull(byId::get).sortedBy { it.taken }
                        StrayCard(PersonCard(s.person, face?.let { f -> byId[f.photoId] ?: catalog.firstOrNull { it.id == f.photoId } }, face), shots, s.likely)
                    }
                }
                .getOrDefault(emptyList())
        }

    private var namedSome = false

    /** Takes the last answer back. Only touched while [LibraryCore.naming] is held. */
    private var takeBack: (() -> Unit)? = null

    /** [write] returns how to take the answer back. [people]: it changed who is on the People page. */
    private fun answer(people: Boolean = false, write: () -> (() -> Unit)) {
        namedSome = true
        viewModelScope.launch {
            core.naming.withLock {
                takeBack = null
                withContext(Dispatchers.IO) { runCatching(write) }.onSuccess { takeBack = it }.onFailure { message("Not saved. Try again.") }
                if (people) loadPeople(art = false)
            }
        }
    }

    private val skipped by lazy { app.getSharedPreferences("skipped_faces", android.content.Context.MODE_PRIVATE) }

    private fun answered(face: Long) = mutable.update { s -> s.copy(guesses = s.guesses?.filterNot { it.face.id == face }) }

    val isThisAnswers =
        IsThisAnswers(
            yes = { face, person ->
                answered(face)
                answer(people = true) {
                    val before = Faces.tell(app, face, person)
                    return@answer { Faces.unjoin(app, before) }
                }
            },
            no = { face, person ->
                answered(face)
                answer {
                    Faces.refuse(app, listOf(face), person)
                    return@answer { Faces.refuse(app, listOf(face), person, not = false) }
                }
            },
            skip = { face ->
                answered(face)
                answer {
                    skipped.edit().putBoolean(face.toString(), true).apply()
                    return@answer { skipped.edit().remove(face.toString()).apply() }
                }
            },
            undo = {
                viewModelScope.launch {
                    core.naming.withLock {
                        val back = takeBack
                        takeBack = null
                        withContext(Dispatchers.IO) { runCatching { back?.invoke() } }.onFailure { message("Not undone. Try again.") }
                        loadPeople(art = false)
                    }
                    findGuesses()
                }
            },
        )

    /** Who is in one photo, for the viewer. */
    fun photoWho(state: UiState): PhotoWho? {
        if (!state.peopleLoaded) return null
        suspend fun say(write: () -> Unit) {
            namedSome = true
            core.naming.withLock {
                takeBack = null
                withContext(Dispatchers.IO) { runCatching(write) }.onFailure { message("Not saved. Try again.") }
            }
        }
        return PhotoWho(
            state.people,
            state.meId.takeIf { state.meConfirmed },
            load = { photo -> core.naming.withLock { withContext(Dispatchers.IO) { runCatching { Faces.inPhoto(app, photo.id) }.getOrDefault(emptyList()) } } },
            them = { face, id -> say { Faces.place(app, listOf(face.id), id) } },
            someoneNew = { face, name ->
                say { Faces.placeNew(app, listOf(face.id), name) }
                loadPeople(art = false)
            },
            nobody = { face -> say { Faces.placeStrangers(app, listOf(face.id), sure = true) } },
            add = { photo, id -> say { Faces.addTo(app, photo.id, id) } },
            remove = { photo, id -> say { Faces.takeFrom(app, photo.id, id) } },
            finished = ::doneNaming,
        )
    }

    /** Faces that are probably somebody, to ask about. */
    suspend fun findGuesses() {
        if (!state.value.peopleLoaded || catalog.isEmpty()) return
        val byId = catalog.associateBy { it.id }
        val cards = state.value.people.associateBy { it.person.id }
        val found =
            withContext(Dispatchers.IO) {
                runCatching { core.naming.withLock { Faces.guesses(app) } }.getOrDefault(emptyList()).mapNotNull { g ->
                    if (skipped.contains(g.face.id.toString())) null else cards[g.person]?.let { card -> byId[g.face.photoId]?.let { IsThisPerson(g.face, it, card) } }
                }
            }
        mutable.update { it.copy(guesses = found) }
    }

    private var regrouped = false

    /** A better grouping is used at once. Reading photos may wait for the charger; this takes seconds. */
    suspend fun regroupAfterUpdate() {
        if (regrouped) return
        regrouped = true
        if (withContext(Dispatchers.IO) { runCatching { Faces.outdated(app) }.getOrDefault(false) }) regroup()
    }

    /** Done naming for now: people and trips follow from the new names. */
    fun doneNaming() {
        if (!namedSome) return
        namedSome = false
        regroup()
    }

    /** Groups faces again, after any answer still being written. */
    private fun regroup() =
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { core.naming.withLock { Faces.regroup(app) } } }
            loadPeople(art = false)
            sorter.forget()
            refresh(force = true)
        }

    /** Ids of [photos] that [me], the owner, is in too; none when [personId] is the owner. */
    fun together(personId: Long, me: Long?, photos: List<Photo>): Set<Long> =
        me?.takeIf { it != personId }?.let { m -> photosOf(m).mapTo(HashSet()) { it.id }.apply { retainAll(photos.mapTo(HashSet()) { it.id }) } }.orEmpty()

    /** Photo ids where this person appears, newest first. */
    fun photosOf(personId: Long): List<Photo> {
        val byId = catalog.associateBy { it.id }
        return runCatching { Faces.photosOf(app, personId) }.getOrDefault(emptyList()).mapNotNull(byId::get).sortedByDescending { it.taken }
    }

    private fun people(action: () -> Unit) =
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching(action) }
            loadPeople(art = false)
            sorter.forget()
            refresh(force = true)
        }

    fun setMe(personId: Long?) = people { Faces.setMe(app, personId) }

    fun renamePerson(personId: Long, name: String?) = people { Faces.rename(app, personId, name?.trim()?.takeIf { it.isNotEmpty() }) }

    fun mergePeople(keep: Long, drop: Long) = people { Faces.merge(app, keep, drop) }

    fun hidePerson(personId: Long) = people { Faces.hide(app, personId, true) }

    fun showPerson(personId: Long) = people { Faces.showAgain(app, personId) }

    /** Statue or artwork, a stranger, or (null) a real person again. */
    fun markPerson(personId: Long, kind: String?) = people { Faces.setKind(app, personId, kind) }

    fun markPeople(ids: List<Long>, kind: String) {
        mutable.update { s -> s.copy(people = s.people.filterNot { it.person.id in ids }) }
        people { ids.forEach { Faces.setKind(app, it, kind) } }
    }

    fun hidePeople(ids: List<Long>) {
        mutable.update { s -> s.copy(people = s.people.filterNot { it.person.id in ids }) }
        people { ids.forEach { Faces.hide(app, it, true) } }
    }
}
