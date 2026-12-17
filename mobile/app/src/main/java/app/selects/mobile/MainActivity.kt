package app.selects.mobile

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.platform.LocalContext
import android.net.Uri
import android.provider.Settings as AndroidSettings
import app.selects.mobile.ui.OnboardingStep
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.activity.SystemBarStyle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesomeMosaic
import androidx.compose.material.icons.filled.AutoAwesomeMosaic
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.People
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.selects.mobile.ui.*
import app.selects.mobile.ui.design.GlassTabHost
import app.selects.mobile.ui.design.TabItem
import androidx.compose.ui.Alignment
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val openTab = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Appearance.load(this)
        Updates.start(this)
        LastCrash.watch(this)
        Work.matchCharging(this)
        openTab.value = intent?.getStringExtra("tab")
        setContent {
            SelectsTheme {
                // Status and navigation bar icons follow the app's theme, which can differ from the phone's.
                val dark = Selects.dark
                DisposableEffect(dark) {
                    val style = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                    onDispose {}
                }
                SelectsApp(openTab)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openTab.value = intent.getStringExtra("tab")
    }
}

private val Tabs =
    listOf(
        // Outlined while unselected; filled only on the active tab.
        TabItem("Trips", Icons.Outlined.AutoAwesomeMosaic, Icons.Filled.AutoAwesomeMosaic),
        TabItem("People", Icons.Outlined.People, Icons.Filled.People),
        TabItem("Clean up", Icons.Outlined.CleaningServices, Icons.Filled.CleaningServices),
    )

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SelectsApp(openTab: MutableState<String?>, model: LibraryViewModel = viewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val update by Updates.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val stackState = rememberSaveable { mutableStateOf(listOf<String>()) }
    var stack by stackState
    val route = stack.lastOrNull()?.let(::decode)
    val nav = remember(stackState, model) { Nav(stackState, model::show) }
    fun push(route: Route) = nav.push(route)
    fun pop() = nav.pop()
    fun openPhotos(photos: List<Photo>, index: Int) = nav.openPhotos(photos, index)
    LaunchedEffect(openTab.value) {
        if (openTab.value == "cleanup") {
            tab = 2
            stack = emptyList()
            openTab.value = null
        }
    }
    BackHandler(stack.isNotEmpty()) { pop() }

    val context = LocalContext.current
    val activity = LocalActivity.current
    // Ask until Android stops showing its dialog; then Settings is the only way to turn access on.
    var onboarding by rememberSaveable { mutableStateOf(OnboardingStep.Ask) }
    val access =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val rationale = activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, MediaAccess.permissions().first())
            OnboardingStep.after(MediaAccess.any(context), rationale)?.let { onboarding = it }
            model.onAccessChanged()
        }
    // Coming back from Settings (or a "Select photos" change) picks access up without a restart.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (state.loaded && state.hasAccess != MediaAccess.any(context)) model.onAccessChanged()
    }
    // Android 9, coming from a version that only asked to read: Android grants this without a question.
    LaunchedEffect(state.hasAccess) { if (state.hasAccess && !MediaAccess.canSave(context)) access.launch(MediaAccess.permissions()) }
    val launchers = rememberLaunchers(model, scope)
    val google: app.selects.mobile.GoogleBatchModel = viewModel()
    val googleUi by google.state.collectAsStateWithLifecycle()
    var askGoogle by remember { mutableStateOf<IntentSenderRequest?>(null) }
    val googleAnswer =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { answer ->
            scope.launch {
                val next = google.answered(answer.resultCode == Activity.RESULT_OK)
                if (next != null) askGoogle = next
                // The questions are over: the library looks at what moved and what is gone.
                else model.readNew()
            }
        }
    LaunchedEffect(askGoogle) {
        askGoogle?.let {
            askGoogle = null
            googleAnswer.launch(it)
        }
    }
    // Opening, stopping or ending a batch changes which photos are in the trips.
    val visible = googleUi.saved.waiting to googleUi.saved.batch?.id
    var shownFor by remember { mutableStateOf(visible) }
    LaunchedEffect(visible) {
        if (shownFor != visible) {
            shownFor = visible
            model.refresh(force = true)
        }
    }
    LaunchedEffect(googleUi.message) {
        googleUi.message?.let {
            model.message(it)
            google.clearMessage()
            model.refresh(force = true)
        }
    }
    val snackbar = remember { SnackbarHostState() }
    // Keeps each screen's scroll position, open sections and selection while a photo is open,
    // so Back returns to the same place.
    val saved = rememberSaveableStateHolder()
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            model.message(null)
        }
    }

    if (state.loaded && !state.hasAccess) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Onboarding(
                onboarding,
                allow = { access.launch(MediaAccess.permissions()) },
                openSettings = {
                    context.startActivity(
                        Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                },
            )
        }
        return
    }

    val photosById = remember(state.albums) { state.albums.flatMap { it.photos }.associateBy { it.id } }
    val cleanupById =
        remember(state.albumCleanup, state.deepCleanup, state.space.protectedPhotos) {
            ((state.albumCleanup + state.deepCleanup)
                .flatMap { listOfNotNull(it.keeper) + it.candidates } + state.space.protectedPhotos)
                .associateBy { it.id }
        }
    // Face, eye and aesthetic readings from the trips, for Clean up's reasons and regret check.
    val signalsOf: (Long) -> app.selects.mobile.PhotoSignals? = remember(state.culls) { { id -> state.culls.values.firstNotNullOfOrNull { it.signals[id] } } }

    // The tab bar floats over the tab roots and over a trip or album opened from them; task screens
    // (viewer, review, story, clean-up piles...) get the whole height.
    val showTabs = route == null || route is Route.Album
    val reduced = app.selects.mobile.ui.design.rememberReducedMotion()
    GlassTabHost(
        items = Tabs,
        selected = tab,
        onSelect = { i ->
            // Tapping a tab from inside a trip goes to that tab's root.
            tab = i
            stack = emptyList()
        },
        showTabBar = showTabs,
        overlay = { bottom ->
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + app.selects.mobile.ui.Space.xs))
        },
    ) { insets ->
        SharedTransitionLayout(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = route?.let(::encode) ?: "tab$tab",
            // Photos fly between grid and viewer as shared elements; screens cross-fade. Both snap
            // when the phone's animations are off.
            transitionSpec = { if (reduced) EnterTransition.None togetherWith ExitTransition.None else fadeIn() togetherWith fadeOut() },
            label = "screen",
            modifier = Modifier.fillMaxSize(),
        ) { target ->
            CompositionLocalProvider(LocalSharedScope provides this@SharedTransitionLayout, LocalScreenScope provides this) {
            saved.SaveableStateProvider(target) {
            Box(Modifier.fillMaxSize()) {
                when (val current = decode(target)) {
                    is Route.Album -> {
                        WithAlbum(state, current.key, ::pop) { album ->
                            if (album.group.kind == GroupKind.JOURNEY)
                                JourneyScreen(
                                    album,
                                    state.culls[album.key],
                                    album.group.chapters.mapNotNull { key -> state.albums.firstOrNull { it.key == key } },
                                    state,
                                    insets,
                                    placeOf = model::placeOf,
                                    back = ::pop,
                                    open = { photos, index -> openPhotos(photos, index) },
                                    // A chapter opens on top of the journey, so back returns to it.
                                    openChapter = { push(Route.Album(it.key)) },
                                    story = { push(Route.Story(album.key)) },
                                    rename = { model.rename(album.key, it) },
                                    removeFromBest = { model.removeFromBest(it) },
                                )
                            else if (album.group.kind == GroupKind.TRIP)
                                TripScreen(
                                    album,
                                    state.culls[album.key],
                                    insets,
                                    savedCover = app.selects.mobile.ui.coverOf(album, state),
                                    placeOf = model::placeOf,
                                    back = ::pop,
                                    open = { photos, index -> openPhotos(photos, index) },
                                    review = { push(Route.Review(album.key)) },
                                    story = { push(Route.Story(album.key)) },
                                    openRejected = { push(Route.Rejected(album.key)) },
                                    openBurst = { push(Route.Burst(album.key, it)) },
                                    rename = { model.rename(album.key, it) },
                                    extras = state.storyPiles.firstOrNull { app.selects.mobile.StoryBudget.key(it.kind) == album.key }?.candidates.orEmpty(),
                                    openExtras = {
                                        state.storyPiles.firstOrNull { app.selects.mobile.StoryBudget.key(it.kind) == album.key }?.let { push(Route.CleanKind(it.kind, false)) }
                                    },
                                    addToBest = { model.addToBest(it) },
                                    removeFromBest = { model.removeFromBest(it) },
                                    teach = { push(Route.Taste(album.key)) },
                                    carousel = { push(Route.Carousel(album.key)) },
                                    friends = { push(Route.Friends(album.key)) },
                                )
                            else
                                AlbumScreen(
                                    album,
                                    insets,
                                    back = ::pop,
                                    open = { push(Route.Viewer(album.key, it)) },
                                    rename = { model.rename(album.key, it) },
                                )
                        }
                    }
                    is Route.Viewer -> {
                        val album = state.albums.firstOrNull { it.key == current.key }
                        Viewer(album?.photos.orEmpty(), current.index, ::pop, model::notes, model.photoWho(state), model::decide)
                    }
                    is Route.Photos ->
                        Viewer(
                            current.ids.mapNotNull { cleanupById[it] ?: photosById[it] ?: model.shown(it) },
                            current.index,
                            ::pop,
                            model::notes,
                            model.photoWho(state),
                            model::decide,
                        )
                    Route.Models -> ModelsScreen(insets, ::pop)
                    is Route.Review -> {
                        WithAlbum(state, current.key, ::pop) { album -> ReviewScreen(album, state.culls[album.key], insets, ::pop, model::decide) }
                    }
                    is Route.Burst -> {
                        // The list is fixed while choosing, so decisions do not reshuffle it.
                        val stacks = remember(current.key) { state.culls[current.key]?.stacks.orEmpty() }
                        WithAlbum(state, current.key, ::pop) { album -> BurstScreen(album, stacks, current.index, insets, ::pop, model::keepOnly, model::keepAll, state.culls[current.key]?.signals.orEmpty(), if (app.selects.mobile.PhotoShrink.possible) ({ photos -> model.shrinkPhotos(photos) }) else null) }
                    }
                    is Route.Rejected -> {
                        WithAlbum(state, current.key, ::pop) { album ->
                            RejectedScreen(
                                album,
                                state.culls[album.key],
                                insets,
                                back = ::pop,
                                open = { photos, index -> openPhotos(photos, index) },
                                keep = { model.decide(it, "keep") },
                                trash = { photos -> launchers.launchTrash { model.trashPhotosRequest(photos) } },
                            )
                        }
                    }
                    is Route.Story -> {
                        WithAlbum(state, current.key, ::pop) { album ->
                            StoryScreen(album, state.culls[album.key], insets, model::placeOf, ::pop, people = state.people, meId = state.meId) { photos, index ->
                                openPhotos(photos, index)
                            }
                        }
                    }
                    Route.Google ->
                        app.selects.mobile.ui.GooglePhotosScreen(
                            state,
                            googleUi,
                            google,
                            insets,
                            ::pop,
                            scan = model::readNew,
                            poll = { if (!state.paused) model.readNew() },
                            loose = model::sortLoose,
                            openList = { push(Route.GoogleList(it)) },
                            pause = model::pause,
                            resume = model::resume,
                            finish = { scope.launch { google.finish()?.let { askGoogle = it } } },
                            askVideos = { launchers.videoAccess.launch(MediaAccess.videoPermissions()) },
                        )
                    is Route.GoogleList ->
                        app.selects.mobile.ui.GoogleListScreen(current.kind, googleUi, google, insets, ::pop, loose = model::sortLoose, state = state) { photos, index -> openPhotos(photos, index) }
                    Route.Everyday -> EverydayScreen(state, insets, ::pop) { push(Route.Album(it.key)) }
                    Route.Settings -> {
                        val jobs by remember { Jobs.watch(context) }.collectAsStateWithLifecycle(null)
                        SettingsScreen(
                            state,
                            insets,
                            back = ::pop,
                            openFolders = { push(Route.Folders) },
                            openHomeTowns = { push(Route.HomeTowns) },
                            openAdvanced = { push(Route.Models) },
                            openTotals = { push(Route.Space(SPACE_TOTALS)) },
                            openJobs = { push(Route.Space(app.selects.mobile.ui.SPACE_JOBS)) },
                            openCrashes = { push(Route.Space(app.selects.mobile.ui.SPACE_CRASHES)) },
                            working = jobs?.word,
                            changed = model::settingsChanged,
                            teach = { push(Route.Taste("")) },
                            liked = { push(Route.Liked) },
                            clearTaste = {
                                scope.launch {
                                    if (model.clearTaste()) model.message("Your taste is cleared")
                                }
                            },
                        )
                    }
                    is Route.Taste ->
                        TasteSession(
                            insets,
                            ::pop,
                            load = { model.tasteRounds(current.key.ifEmpty { null }) },
                            finish = { answers -> model.teach(current.key.ifEmpty { null }, answers) },
                            keep = { answers -> model.teachLater(current.key.ifEmpty { null }, answers) },
                            putBack = model::putBackTaste,
                            open = { photos, index -> openPhotos(photos, index) },
                        )
                    Route.Liked -> {
                        var liked by remember { mutableStateOf<List<app.selects.mobile.Photo>?>(null) }
                        LaunchedEffect(Unit) { liked = model.likedPhotos() }
                        fun change(what: suspend () -> Unit) {
                            scope.launch {
                                what()
                                liked = model.likedPhotos()
                            }
                        }
                        app.selects.mobile.ui.LikedScreen(
                            liked,
                            insets,
                            ::pop,
                            open = { photos, index -> openPhotos(photos, index) },
                            remove = { ids -> change { model.unlike(ids) } },
                            undo = if (liked != null && model.canUndoTaste) ({ change { model.undoTaste() } }) else null,
                            clear = { change { model.clearTaste() } },
                            teach = { push(Route.Taste("")) },
                        )
                    }
                    is Route.Carousel -> {
                        WithAlbum(state, current.key, ::pop) { album ->
                            CarouselScreen(album, state.culls[album.key], insets, model::placeOf, ::pop) { photos, index -> openPhotos(photos, index) }
                        }
                    }
                    is Route.Friends -> {
                        val bundles = remember(state.culls, state.people) { state.culls[current.key]?.let { app.selects.mobile.ShareSets.friends(it, state.people, state.meId) }.orEmpty() }
                        WithAlbum(state, current.key, ::pop) { album ->
                            var strays by remember(current.key) { mutableStateOf(emptyList<app.selects.mobile.StrayCard>()) }
                            LaunchedEffect(current.key, state.people) {
                                strays = model.straysIn(state.culls[current.key]?.verdicts.orEmpty().filter { it.pile != app.selects.mobile.Pile.REJECTED }.map { it.photo })
                            }
                            FriendBundlesScreen(
                                album,
                                bundles,
                                insets,
                                ::pop,
                                strays = strays,
                                people = state.people,
                                meId = state.meId,
                                isThem = { stray, person -> model.mergePeople(person, stray) },
                                isNobody = { model.markPeople(listOf(it), app.selects.mobile.faces.Person.STRANGER) },
                            ) {
                                push(Route.Friend(album.key, it.personId))
                            }
                        }
                    }
                    is Route.Friend -> {
                        val bundle = remember(state.culls, state.people) { state.culls[current.key]?.let { app.selects.mobile.ShareSets.friends(it, state.people, state.meId) }?.firstOrNull { it.personId == current.id } }
                        if (bundle == null) LaunchedEffect(Unit) { pop() }
                        else FriendBundleScreen(bundle, insets, ::pop) { photos, index -> openPhotos(photos, index) }
                    }
                    Route.HomeTowns ->
                        HomeTownsScreen(state, insets, ::pop, model::searchPlaces, model::describePlace, model::addHomeTown, model::removeHomeTown)
                    Route.Search ->
                        SearchScreen(
                            state,
                            insets,
                            ::pop,
                            placeOf = model::placeOf,
                            photosOf = model::photosOf,
                            openAlbum = { push(Route.Album(it.key)) },
                            openPerson = { push(Route.Person(it)) },
                            openPhotos = { list, index -> openPhotos(list, index) },
                        )
                    is Route.Person -> {
                        WithPerson(state, current.id, ::pop) { card ->
                            val photos = remember(card, state.albums) { model.photosOf(card.person.id) }
                            val only = remember(card, state.albums) { model.onlyPhotosOf(card.person.id).size }
                            PersonScreen(
                                card,
                                state,
                                insets,
                                photos,
                                back = ::pop,
                                open = { list, index -> openPhotos(list, index) },
                                rename = { model.renamePerson(card.person.id, it) },
                                setMe = { model.setMe(card.person.id) },
                                merge = { other ->
                                    model.mergePeople(other, card.person.id)
                                    pop()
                                },
                                hide = {
                                    model.hidePerson(card.person.id)
                                    pop()
                                },
                                show = { model.showPerson(card.person.id) },
                                mark = { kind ->
                                    model.markPerson(card.person.id, kind)
                                    pop()
                                },
                                only = only,
                                openOnly = { push(Route.OnlyThem(card.person.id)) },
                                together = remember(card, state.meId, state.albums) { state.meId?.takeIf { it != card.person.id && state.meConfirmed }?.let { me -> model.photosOf(me).mapTo(HashSet()) { it.id }.apply { retainAll(photos.mapTo(HashSet()) { it.id }) } }.orEmpty() },
                                best = { list, both -> model.bestOf(list, setOfNotNull(card.person.id, state.meId.takeIf { both })) },
                                setCover = { model.setCover(card.person.id, it) },
                                openFlipbook = { push(Route.Flipbook(card.person.id)) },
                            )
                        }
                    }
                    Route.Without ->
                        app.selects.mobile.ui.WithoutScreen(
                            state.people,
                            state.meId.takeIf { state.meConfirmed },
                            insets,
                            ::pop,
                            find = model::withoutPeople,
                            saved = model::savedWithout,
                            open = { list, index -> openPhotos(list, index) },
                            trash = { list -> launchers.launchTrash { model.trashPhotosRequest(list, suggested = true) } },
                            version = state.galleryCount to state.people,
                        )
                    Route.Who -> {
                        LaunchedEffect(state.people, state.galleryCount) { if (state.guesses == null) model.findGuesses() }
                        app.selects.mobile.ui.IsThisScreen(state.guesses, state.meId.takeIf { state.meConfirmed }, insets, ::pop, model.isThisAnswers, model::doneNaming)
                    }
                    is Route.Flipbook -> {
                        WithPerson(state, current.id, ::pop) { card -> app.selects.mobile.ui.FlipbookScreen(card.person.name.takeIf { card.person.id != state.meId || !state.meConfirmed }, insets, ::pop, load = { model.flipbook(card.person.id) }, out = remember { model.leftOut(card.person.id) }, keepOut = { model.leaveOut(card.person.id, it) }) }
                    }
                    is Route.OnlyThem -> {
                        WithPerson(state, current.id, ::pop) { card ->
                            val photos = remember(card, state.albums) { model.onlyPhotosOf(card.person.id) }
                            OnlyThemScreen(
                                card,
                                photos,
                                insets,
                                back = ::pop,
                                open = { list, index -> openPhotos(list, index) },
                                trash = { list -> launchers.launchTrash { model.trashPhotosRequest(list) } },
                            )
                        }
                    }
                    is Route.CleanKind -> {
                        val trips = remember(state.albums) { app.selects.mobile.ByTrip.spans(state.albums) }
                        val cleanupScope = if (current.deep) CleanupScope.DEEP else CleanupScope.ALBUMS
                        val strangers = current.kind == app.selects.mobile.Cleanup.STRANGERS
                        CleanKindScreen(
                            current.kind,
                            if (strangers) listOf(CleanupGroup(current.kind, null, state.strangerPhotos))
                            else if (current.deep) state.deepCleanup + state.storyPiles
                            else state.albumCleanup + state.storyPiles,
                            insets,
                            back = ::pop,
                            open = { photos, index -> openPhotos(photos, index) },
                            clear = { selected ->
                                launchers.launchTrash {
                                    if (strangers) model.trashPhotosRequest(state.strangerPhotos.filter { it.id in selected }, suggested = true)
                                    else model.trashRequest(selected, cleanupScope)
                                }
                            },
                            likeThis = if (strangers) null else model::photosLike,
                            spare = if (strangers) null else { example, ids -> model.spare(current.kind, example, ids) },
                            signals = signalsOf,
                            protect = if (strangers) null else { photo, on -> model.protectPhoto(photo, on) },
                            placeOf = model::placeOf,
                            shrink = if (app.selects.mobile.PhotoShrink.possible) ({ photos -> model.shrinkPhotos(photos) }) else null,
                            trips = trips,
                        )
                    }
                    is Route.Space -> {
                        val trips = remember(state.albums) { app.selects.mobile.ByTrip.spans(state.albums) }
                        when (current.kind) {
                            SPACE_VIDEOS -> BigVideosScreen(state.space.videos, insets, ::pop, trips, state.space.keptOriginals, model::shrinkVideos)
                            SPACE_CLEARED -> ClearedScreen(
                                    state.space.cleared,
                                    insets,
                                    ::pop,
                                    deleteForGood = { items -> model.deleteForGoodRequest(items)?.let { launchers.deleteForGood.launch(it) } },
                                    restore = { items -> model.restoreRequest(items)?.let { launchers.restore.launch(it) } },
                                    trips = trips,
                                )
                            app.selects.mobile.ui.SPACE_JOBS -> {
                                val jobs by remember { Jobs.watch(context) }.collectAsStateWithLifecycle(null)
                                app.selects.mobile.ui.JobsScreen(jobs, insets, ::pop, model::pause, model::resume)
                            }
                            app.selects.mobile.ui.SPACE_CRASHES -> {
                                val crashes by androidx.compose.runtime.produceState<List<LastCrash.Entry>?>(null) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { LastCrash.entries(context) } }
                                app.selects.mobile.ui.CrashLogScreen(crashes, insets, ::pop)
                            }
                            SPACE_TOTALS -> {
                                LaunchedEffect(Unit) { model.readTotals() }
                                TotalsScreen(state, insets, ::pop)
                            }
                            SPACE_LONG -> LongVideosScreen(state.space.longVideos, insets, ::pop, model::findMoment, trips, model::keepPart)
                            SPACE_REPLACED ->
                                ReplacedScreen(state.space.replaced, insets, ::pop, trips, keep = { chosen -> scope.launch { model.keepOriginals(chosen)?.let { launchers.dropCopies.launch(it) } } }) { chosen ->
                                    launchers.launchTrash { model.trashReplacedRequest(chosen) }
                                }
                            SPACE_PROTECTED ->
                                ProtectedScreen(state.space.protectedPhotos, insets, ::pop, open = { photos, index -> openPhotos(photos, index) }, unprotect = model::unprotect)
                            else -> {
                                val copies = current.kind == SPACE_RAW_COPIES
                                RawScreen(
                                    copies,
                                    if (copies) state.space.rawCopies else state.space.oldRaws,
                                    insets,
                                    ::pop,
                                    open = { photos, index -> openPhotos(photos, index) },
                                    trips = trips,
                                ) { chosen ->
                                    if (copies) launchers.launchTrash { model.trashRawsRequest(chosen) } else model.convertRaws(chosen.map { it.id })
                                }
                            }
                        }
                    }
                    Route.Folders ->
                        FoldersScreen(state.folders, insets, ::pop) { folder, on -> model.setTracked(folder.id, on) }
                    null ->
                        if (target == "tab1") {
                            LaunchedEffect(state.people, state.galleryCount) { model.findGuesses() }
                            PeopleScreen(
                                state,
                                insets,
                                null,
                                open = { push(Route.Person(it.person.id)) },
                                setMe = { model.setMe(it) },
                                markArt = model::markArt,
                                keepPeople = model::keepAsPeople,
                                strangers = { model.markPeople(it, app.selects.mobile.faces.Person.STRANGER) },
                                hide = model::hidePeople,
                                openStrangerPhotos = { push(Route.CleanKind(app.selects.mobile.Cleanup.STRANGERS, false)) },
                                openWithout = { push(Route.Without) },
                                openWho = { push(Route.Who) },
                            )
                        } else if (target == "tab2")
                            CleanupScreen(
                                state,
                                insets,
                                startDeep = {
                                    if (Build.VERSION.SDK_INT >= 33 && !Work.canNotify(model.getApplication()))
                                        launchers.notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    else model.deepCleanup()
                                },
                                pause = model::pause,
                                resume = model::resume,
                                openKind = { kind, cleanupScope -> push(Route.CleanKind(kind, cleanupScope == CleanupScope.DEEP)) },
                                openSpace = { if (it == SPACE_DATES) model.fixDates() else push(Route.Space(it)) },
                                askVideos = { launchers.videoAccess.launch(MediaAccess.videoPermissions()) },
                                google = googleUi,
                                openGoogle = { push(Route.Google) },
                            )
                        else
                            AlbumsScreen(
                                state,
                                insets,
                                openAlbum = { push(Route.Album(it.key)) },
                                openSearch = { push(Route.Search) },
                                openSettings = { push(Route.Settings) },
                                openHomeTowns = { push(Route.HomeTowns) },
                                openEveryday = { push(Route.Everyday) },
                                notice =
                                    if (update.release != null || googleUi.saved.batch != null)
                                        ({
                                            androidx.compose.foundation.layout.Column {
                                                if (update.release != null) UpdateNotice(update)
                                                if (googleUi.saved.batch != null) app.selects.mobile.ui.GoogleRow(googleUi) { push(Route.Google) }
                                            }
                                        })
                                    else null,
                                allowLocation = {
                                    if (Build.VERSION.SDK_INT >= 29)
                                        launchers.location.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
                                },
                                pause = model::pause,
                                resume = model::resume,
                            )
                }
            }
            }
            }
        }
        }
    }
}

/** Android's own screens the app opens: permissions, and its trash and delete questions. */
internal class Launchers(
    val location: ActivityResultLauncher<String>,
    val notifications: ActivityResultLauncher<String>,
    val deleteForGood: ActivityResultLauncher<IntentSenderRequest>,
    val restore: ActivityResultLauncher<IntentSenderRequest>,
    val dropCopies: ActivityResultLauncher<IntentSenderRequest>,
    val videoAccess: ActivityResultLauncher<Array<String>>,
    private val trash: ActivityResultLauncher<IntentSenderRequest>,
    private val scope: CoroutineScope,
) {
    /** Android's trash question, once [request] has made it; nothing when it makes none. */
    fun launchTrash(request: suspend () -> IntentSenderRequest?) {
        scope.launch { request()?.let { trash.launch(it) } }
    }
}

@Composable
private fun rememberLaunchers(model: LibraryViewModel, scope: CoroutineScope): Launchers {
    val location =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            model.onAccessChanged()
        }
    val notifications =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            model.deepCleanup()
        }
    val deleteForGood =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { model.deletedForGood(it.resultCode == Activity.RESULT_OK) }
    val restore =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { model.restored(it.resultCode == Activity.RESULT_OK) }
    val dropCopies =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { model.copiesDropped() }
    val videoAccess =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { model.loadSpace() }
    val trash =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            model.trashResult(it.resultCode == Activity.RESULT_OK)
        }
    return remember(location, notifications, deleteForGood, restore, dropCopies, videoAccess, trash, scope) {
        Launchers(location, notifications, deleteForGood, restore, dropCopies, videoAccess, trash, scope)
    }
}

/** The trip or album [key], or back when it is gone. */
@Composable
private fun WithAlbum(state: UiState, key: String, pop: () -> Unit, content: @Composable (Album) -> Unit) {
    val album = state.albums.firstOrNull { it.key == key }
    if (album == null) LaunchedEffect(Unit) { pop() } else content(album)
}

/** A person, also a hidden one, or back when they are gone. */
@Composable
private fun WithPerson(state: UiState, id: Long, pop: () -> Unit, content: @Composable (PersonCard) -> Unit) {
    val card = (state.people + state.hiddenPeople).firstOrNull { it.person.id == id }
    if (card == null) LaunchedEffect(Unit) { pop() } else content(card)
}
