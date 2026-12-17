package app.selects.mobile.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.selects.mobile.db.Photo
import app.selects.mobile.ui.Corners
import app.selects.mobile.ui.Selects
import app.selects.mobile.ui.Space
import app.selects.mobile.ui.Thumb

/**
 * The one section header: title (titleLarge), an optional count or short meta (labelLarge,
 * onSurfaceVariant, tabular digits) and an optional text action at the end. Always one line and
 * the same height, so sections keep one rhythm: [Space.Section] above, [Space.HeaderGap] below.
 * Where the number is the point (Best of the trip, Close calls, a pile's photos) pass [editorial]:
 * the count is set large in Funnel ([SelectsType.editorialCount]), still muted, on the baseline.
 * The action is full ink when it does something here ("Tick all", "Select all"); pass [link] when it
 * goes somewhere or shows more ("See all", "Show all", "Go through"): silver.
 */
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    count: Int? = null,
    meta: String? = null,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    /** Space above the title. The first section under a hero or title uses less. */
    top: Dp = Space.Section,
    /** Set [count] as the large editorial number. */
    editorial: Boolean = false,
    /** The action navigates or reveals (silver [ButtonKind.Link]) rather than acts. */
    link: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    // The row is 48dp so a text action keeps a full touch target; its 12dp of slack above and below
    // the 24dp title line is taken out of the spacing, so the visible gaps stay 32 above / 12 below.
    val slack = 12.dp
    Box(
        modifier
            .fillMaxWidth()
            .padding(top = (top - slack).coerceAtLeast(0.dp), bottom = (Space.HeaderGap - slack).coerceAtLeast(0.dp))
            .height(48.dp)
    ) {
        Row(
            Modifier.align(Alignment.CenterStart).padding(start = Space.Gutter, end = if (action != null) 120.dp else Space.Gutter),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = Selects.type.titleLarge, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).alignByBaseline())
            val tail = meta ?: count?.let { "%,d".format(it) }
            if (tail != null)
                Text(
                    tail,
                    style = if (editorial && meta == null) Selects.type.editorialCount else Selects.type.labelLarge,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(start = if (editorial) Space.s else Space.xs).alignByBaseline(),
                )
        }
        if (action != null && onAction != null)
            SelectsButton(
                action,
                onAction,
                kind = if (link) ButtonKind.Link else ButtonKind.Tertiary,
                size = ButtonSize.S,
                // The text ends on the gutter: the button's own 12dp padding sits outside it.
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = Space.Gutter),
                flush = Flush.End,
            )
    }
}

/**
 * One list row: leading thumb (48dp) or plain icon (24dp, muted, on the gutter), title, optional
 * subtitle, then the trailing column. Min height 56dp (one line) or 72dp (two), titles and
 * subtitles one line each, so rows never change height.
 *
 * Trailing is one fixed shape for every navigating row: a [value] column of fixed width (sizes and
 * counts, tabular, end-aligned; pass "" to keep the column with nothing in it) and a chevron. The
 * row itself is the tap target; no buttons inside a navigating row. [trailing] is for a control
 * (a switch, a checkbox) instead. [link] marks a row that teaches or explains ("Teach it your
 * taste"): its value and chevron turn silver, like any link.
 */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    value: String? = null,
    chevron: Boolean = onClickDefaultChevron(trailing),
    link: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (subtitle != null) 72.dp else 56.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = Space.Gutter, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Box(contentAlignment = Alignment.Center) { leading() }
            Spacer(Modifier.width(Space.m))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(title, style = Selects.type.titleMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null)
                Text(subtitle, style = Selects.type.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) {
            Spacer(Modifier.width(Space.s))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xxs)) { trailing() }
        }
        if (value != null)
            Box(Modifier.padding(start = Space.xs).width(RowValueWidth), contentAlignment = Alignment.CenterEnd) { RowValue(value, if (link) Selects.colors.link else scheme.onSurfaceVariant) }
        if (chevron && onClick != null) {
            Spacer(Modifier.width(Space.xxs))
            RowChevron(if (link) Selects.colors.link else scheme.onSurfaceVariant)
        }
    }
}

/** A navigating row shows a chevron unless it carries its own control. */
private fun onClickDefaultChevron(trailing: Any?) = trailing == null

/** The fixed width of a row's value column: "~3.4 GB" or "1,234" in labelLarge, end-aligned. */
val RowValueWidth = 72.dp

/** A row's leading photo: 48dp, 10dp corners. */
@Composable
fun RowThumb(photo: Photo?) {
    if (photo == null) Box(Modifier.size(48.dp).clip(Corners.Thumb).background(MaterialTheme.colorScheme.surfaceContainerHigh))
    else Thumb(photo, Modifier.size(48.dp).clip(Corners.Thumb), size = 192)
}

/**
 * A row's leading icon: a plain 24dp outlined symbol in onSurfaceVariant, sitting on the gutter. No
 * disc behind it (only photos get a shape in a row).
 */
@Composable
fun RowIcon(icon: ImageVector, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
}

/** A row's trailing value (a size or count): tabular, so it never jitters. */
@Composable
fun RowValue(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = Selects.type.labelLarge, color = color, maxLines = 1, softWrap = false)
}

@Composable
fun RowChevron(tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
}

/**
 * A grouped inset panel (iOS/X settings): surfaceContainerLow, 16dp corners, on the gutter. Rows
 * inside ([ListRow], [InsetControl]) carry their own padding and have no dividers between them.
 */
@Composable
fun InsetGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Space.Gutter).clip(Corners.Card).background(MaterialTheme.colorScheme.surfaceContainerLow),
        content = content,
    )
}

/** A labelled control in an [InsetGroup] that is not a row (a segmented choice): title, then the control. */
@Composable
fun InsetControl(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.m)) {
        Text(title, style = Selects.type.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        content()
    }
}

/**
 * A page's line of what this is, right under its large title. Write it to fit one line at 1.0 font
 * scale on a 411dp phone; when it must take two (or the font is larger), the lines are balanced so
 * no word is left alone on the last line.
 */
@Composable
fun PageIntro(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = Selects.type.bodyMedium.copy(lineBreak = LineBreak.Heading, hyphens = Hyphens.None),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xxs),
    )
}

/** [PageIntro] as the list item after the title. Null on an empty page, which says it all in the middle. */
fun LazyListScope.intro(text: String?) {
    if (text == null) return
    item(key = "intro") { PageIntro(text) }
}

/** A size such as "26 MB", which is never split over two lines. */
private val SIZE = Regex("(\\d) ([KMGT]?B)\\b")

/**
 * What a page holds, right under its title: [figure] in the large type Clean up uses, and [text]
 * going on from it in one sentence or two. [end] is a face or a photo beside it.
 */
@Composable
fun PageHead(figure: String, text: String, modifier: Modifier = Modifier, end: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(figure, style = Selects.type.numericDisplay, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text.replace(SIZE, "$1\u00A0$2"),
                style = Selects.type.bodyMedium.copy(lineBreak = LineBreak.Heading),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Space.xxs),
            )
        }
        if (end != null) Box(Modifier.padding(start = Space.m)) { end() }
    }
}

/** [PageHead] as the list item after the title. */
fun LazyListScope.head(figure: String, text: String, end: (@Composable () -> Unit)? = null) = item(key = "intro") { PageHead(figure, text, end = end) }

/**
 * Lets a full-span item of a gutter-inset grid (title, section header, list row, carousel) reach
 * the screen edges, so design components keep their own 20dp gutter inside it.
 */
fun Modifier.bleed(by: Dp = Space.Gutter): Modifier =
    layout { measurable, constraints ->
        val extra = (by * 2).roundToPx()
        val wide =
            if (constraints.hasBoundedWidth) constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra)
            else constraints
        val placeable = measurable.measure(wide)
        val width = if (constraints.hasBoundedWidth) placeable.width - extra else placeable.width
        layout(width, placeable.height) { placeable.place(-by.roundToPx(), 0) }
    }
