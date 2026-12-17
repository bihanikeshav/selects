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
import androidx.compose.foundation.layout.padding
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
import app.selects.mobile.faces.Person as FacePerson
import app.selects.mobile.ui.design.rememberReducedMotion
import kotlinx.coroutines.launch
import app.selects.mobile.work.Work
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.cleanup.Cleanup
import app.selects.mobile.google.GoogleBatchModel
import app.selects.mobile.google.GoogleUi
import app.selects.mobile.update.Updates
import app.selects.mobile.library.Album
import app.selects.mobile.library.CleanupScope
import app.selects.mobile.library.LibraryViewModel
import app.selects.mobile.library.PersonCard
import app.selects.mobile.library.UiState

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
    val ui = model.state.collectAsStateWithLifecycle()
    val state by ui
    val update by Updates.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val stackState = rememberSaveable { mutableStateOf(listOf<String>()) }
    var stack by stackState
    val route = stack.lastOrNull()?.let(::decode)
    val nav = remember(stackState, model) { Nav(stackState, model::show) }
    LaunchedEffect(openTab.value) {
        if (openTab.value == "cleanup") {
            tab = 2
            stack = emptyList()
            openTab.value = null
        }
    }
    BackHandler(stack.isNotEmpty()) { nav.pop() }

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
    val google: GoogleBatchModel = viewModel()
    val googleState = google.state.collectAsStateWithLifecycle()
    val googleUi by googleState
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

    // The tab bar floats over the tab roots and over a trip or album opened from them; task screens
    // (viewer, review, story, clean-up piles...) get the whole height.
    val showTabs = route == null || route is Route.Album
    val reduced = rememberReducedMotion()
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
        val screens = Screens(ui, googleState, model, google, nav, launchers, scope, insets) { askGoogle = it }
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
                // Who is in a photo, for the viewer: made again only when people change.
                val who = remember(state.people, state.meId, state.meConfirmed, state.peopleLoaded) { model.photoWho(state) }
                when (val current = decode(target)) {
                    is Route.Album, is Route.Review, is Route.Burst, is Route.Rejected, is Route.Story, is Route.Taste, Route.Liked, is Route.Carousel, is Route.Friends, is Route.Friend -> screens.TripRoute(current)
                    is Route.Viewer -> {
                        val album = state.albums.firstOrNull { it.key == current.key }
                        Viewer(album?.photos.orEmpty(), current.index, nav::pop, model::notes, who, model::decide)
                    }
                    is Route.Photos ->
                        Viewer(
                            current.ids.mapNotNull { cleanupById[it] ?: photosById[it] ?: model.shown(it) },
                            current.index,
                            nav::pop,
                            model::notes,
                            who,
                            model::decide,
                        )
                    Route.Everyday -> EverydayScreen(state, insets, nav::pop) { nav.push(Route.Album(it.key)) }
                    Route.Settings, Route.Models, Route.Folders, Route.HomeTowns -> screens.SettingsRoute(current)
                    Route.Search ->
                        SearchScreen(
                            state,
                            insets,
                            nav::pop,
                            placeOf = model::placeOf,
                            photosOf = model::photosOf,
                            openAlbum = { nav.push(Route.Album(it.key)) },
                            openPerson = { nav.push(Route.Person(it)) },
                            openPhotos = { list, index -> nav.openPhotos(list, index) },
                        )
                    is Route.Person, Route.Without, Route.Who, is Route.Flipbook, is Route.OnlyThem -> screens.PeopleRoute(current)
                    is Route.CleanKind, is Route.Space, Route.Google, is Route.GoogleList -> screens.CleanupRoute(current)
                    null ->
                        if (target == "tab1") {
                            LaunchedEffect(state.people, state.galleryCount) { model.findGuesses() }
                            PeopleScreen(
                                state,
                                insets,
                                null,
                                open = { nav.push(Route.Person(it.person.id)) },
                                setMe = { model.setMe(it) },
                                markArt = model::markArt,
                                keepPeople = model::keepAsPeople,
                                strangers = { model.markPeople(it, FacePerson.STRANGER) },
                                hide = model::hidePeople,
                                openStrangerPhotos = { nav.push(Route.CleanKind(Cleanup.STRANGERS, false)) },
                                openWithout = { nav.push(Route.Without) },
                                openWho = { nav.push(Route.Who) },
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
                                openKind = { kind, cleanupScope -> nav.push(Route.CleanKind(kind, cleanupScope == CleanupScope.DEEP)) },
                                openSpace = { if (it == SPACE_DATES) model.fixDates() else nav.push(Route.Space(it)) },
                                askVideos = { launchers.videoAccess.launch(MediaAccess.videoPermissions()) },
                                google = googleUi,
                                openGoogle = { nav.push(Route.Google) },
                            )
                        else
                            AlbumsScreen(
                                state,
                                insets,
                                openAlbum = { nav.push(Route.Album(it.key)) },
                                openSearch = { nav.push(Route.Search) },
                                openSettings = { nav.push(Route.Settings) },
                                openHomeTowns = { nav.push(Route.HomeTowns) },
                                openEveryday = { nav.push(Route.Everyday) },
                                notice =
                                    if (update.release != null || googleUi.saved.batch != null)
                                        ({
                                            Column {
                                                if (update.release != null) UpdateNotice(update)
                                                if (googleUi.saved.batch != null) GoogleRow(googleUi) { nav.push(Route.Google) }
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

/** What the screens above the tabs are drawn from. [state] is read when asked, like a delegated state. */
internal class Screens(
    private val ui: State<UiState>,
    private val googleState: State<GoogleUi>,
    val model: LibraryViewModel,
    val google: GoogleBatchModel,
    val nav: Nav,
    val launchers: Launchers,
    val scope: CoroutineScope,
    val insets: PaddingValues,
    val askGoogle: (IntentSenderRequest) -> Unit,
) {
    val state: UiState
        get() = ui.value

    val googleUi: GoogleUi
        get() = googleState.value
}

/** The trip or album [key], or back when it is gone. */
@Composable
internal fun Screens.WithAlbum(key: String, content: @Composable (Album) -> Unit) {
    val album = state.albums.firstOrNull { it.key == key }
    if (album == null) LaunchedEffect(Unit) { nav.pop() } else content(album)
}

/** A person, also a hidden one, or back when they are gone. */
@Composable
internal fun Screens.WithPerson(id: Long, content: @Composable (PersonCard) -> Unit) {
    val card = (state.people + state.hiddenPeople).firstOrNull { it.person.id == id }
    if (card == null) LaunchedEffect(Unit) { nav.pop() } else content(card)
}
