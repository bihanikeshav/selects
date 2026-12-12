package app.selects.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import app.selects.mobile.Album
import app.selects.mobile.Photo
import app.selects.mobile.TripCull
import app.selects.mobile.UiState
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.Carousel
import app.selects.mobile.ui.design.CarouselWidth
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.RowThumb
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SkeletonCarousel
import app.selects.mobile.ui.design.TopBarAction
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.rememberReducedMotion
import app.selects.mobile.ui.design.scrolledPast

/**
 * Several trips back to back, as one: the journey's best photos across every city, then its
 * chapters (one per city, or per country abroad), each opening that trip. Making the story is the
 * one primary action and covers the whole journey; each chapter keeps its own.
 */
@Composable
fun JourneyScreen(
    album: Album,
    cull: TripCull?,
    chapters: List<Album>,
    state: UiState,
    contentPadding: PaddingValues,
    placeOf: (Photo) -> String?,
    back: () -> Unit,
    open: (List<Photo>, Int) -> Unit,
    openChapter: (Album) -> Unit,
    story: () -> Unit,
    rename: (String?) -> Unit,
    removeFromBest: (Photo) -> Unit = {},
) {
    val list = rememberLazyListState()
    var renaming by remember { mutableStateOf(false) }
    val best = cull?.best.orEmpty()
    var peeked by remember { mutableStateOf<Long?>(null) }
    BackHandler(peeked != null) { peeked = null }
    val cover = cull?.covers?.firstOrNull() ?: album.covers.firstOrNull()
    val topInset = contentPadding.calculateTopPadding()
    val pull = remember { Animatable(0f) }
    val reduced = rememberReducedMotion()
    val pullScope = rememberCoroutineScope()
    val stretch = remember(reduced) { heroStretch(pull, pullScope, enabled = !reduced) }

    GlassScaffold(
        contentPadding,
        contentUnderTopBar = true,
        topBar = {
            GlassTopBar(
                album.title,
                topInset = topInset,
                scrolledUnder = list.scrolledPast(0, topInset + TopBarHeight),
                overPhoto = true,
                navigation = back,
                actions = { TopBarAction(Icons.Outlined.Edit, "Rename") { renaming = true } },
            )
        },
        actionBar =
            if (cull == null) null
            else {
                { GlassActionBar { SelectsButton("Make the story", story, Modifier.weight(1f), size = ButtonSize.L, icon = Icons.Outlined.Slideshow) } }
            },
    ) { inner ->
        LazyColumn(state = list, contentPadding = inner, modifier = Modifier.fillMaxSize().nestedScroll(stretch)) {
            item(key = "head") {
                Hero(
                    album,
                    cover,
                    scrolled = { if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else 0f },
                    pull = { pull.value },
                    line = album.subtitle,
                )
            }
            if (cull == null)
                item(key = "sorting") {
                    Column {
                        SectionHeader("Best of the journey", meta = "Sorting this journey", top = Space.l)
                        SkeletonCarousel(CarouselWidth.Large, 4f / 5f, count = 3)
                    }
                }
            if (best.isNotEmpty()) {
                item(key = "best") { SectionHeader("Best of the journey", count = best.size, action = "See all", onAction = { open(best.map { it.photo }, 0) }, top = Space.l, editorial = true, link = true) }
                item(key = "bestRow") {
                    Carousel(best, key = { it.photo.id }, itemWidth = CarouselWidth.Large) { v, i ->
                        BestCard(
                            v,
                            reason = reasonChip(v, placeOf(v.photo)),
                            revealed = peeked == v.photo.id,
                            onOpen = { open(best.map { it.photo }, i) },
                            onReveal = { peeked = if (peeked == v.photo.id) null else v.photo.id },
                            onRemove = {
                                peeked = null
                                removeFromBest(v.photo)
                            },
                        )
                    }
                }
            }
            item(key = "chapters") { SectionHeader("Chapters", count = chapters.size, top = Space.l) }
            chapters.forEach { chapter ->
                item(key = "chapter:${chapter.key}") {
                    val g = glance(chapter, state)
                    ListRow(
                        chapter.title,
                        subtitle =
                            listOfNotNull(
                                    chapter.group.dateLabel.takeIf { it != chapter.title },
                                    "%,d photos".format(chapter.photos.size),
                                    if (g.known) "%,d best".format(g.best) else null,
                                )
                                .joinToString(" · "),
                        leading = { RowThumb(g.picks.firstOrNull() ?: chapter.covers.firstOrNull()) },
                        onClick = { openChapter(chapter) },
                    )
                }
            }
        }
    }
    if (renaming) RenameDialog(album, { renaming = false }, rename)
}
