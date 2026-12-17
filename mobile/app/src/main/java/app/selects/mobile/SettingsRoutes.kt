package app.selects.mobile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.selects.mobile.ui.*
import kotlinx.coroutines.launch
import app.selects.mobile.work.Jobs

/** Settings and the pages opened from it. */
@Composable
internal fun Screens.SettingsRoute(current: Route) {
    when (current) {
        Route.Settings -> {
            val jobs by watchJobs()
            SettingsScreen(
                state,
                insets,
                back = nav::pop,
                openFolders = { nav.push(Route.Folders) },
                openHomeTowns = { nav.push(Route.HomeTowns) },
                openAdvanced = { nav.push(Route.Models) },
                openTotals = { nav.push(Route.Space(SPACE_TOTALS)) },
                openJobs = { nav.push(Route.Space(SPACE_JOBS)) },
                openCrashes = { nav.push(Route.Space(SPACE_CRASHES)) },
                working = jobs?.word,
                changed = model::settingsChanged,
                teach = { nav.push(Route.Taste("")) },
                liked = { nav.push(Route.Liked) },
                clearTaste = {
                    scope.launch {
                        if (model.clearTaste()) model.message("Your taste is cleared")
                    }
                },
            )
        }
        Route.Models -> ModelsScreen(insets, nav::pop)
        Route.Folders ->
            FoldersScreen(state.folders, insets, nav::pop) { folder, on -> model.setTracked(folder.id, on) }
        Route.HomeTowns ->
            HomeTownsScreen(state, insets, nav::pop, model::searchPlaces, model::describePlace, model::addHomeTown, model::removeHomeTown)
        else -> Unit
    }
}

/** What runs in the background now, for Settings and the jobs page. */
@Composable
internal fun watchJobs(): State<Jobs.Now?> {
    val context = LocalContext.current
    return remember { Jobs.watch(context) }.collectAsStateWithLifecycle(null)
}
