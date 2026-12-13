package app.selects.mobile.ui.design

import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Search
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import app.selects.mobile.ui.Corners
import app.selects.mobile.ui.Motion
import app.selects.mobile.ui.Selects
import app.selects.mobile.ui.Space

/** A filter chip: a pill, 36dp. Selected = the solid accent. */
@Composable
fun Chip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val scheme = MaterialTheme.colorScheme
    val container by animateColorAsState(if (selected) Selects.accent.fill else scheme.surfaceContainerHigh, motion(tween(Motion.StandardMs, easing = Motion.Standard)), label = "chip")
    val content = if (selected) Selects.accent.onFill else scheme.onSurface
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    Row(
        modifier
            .height(36.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(Corners.Pill)
            .background(container)
            .selectable(selected, interactionSource = source, indication = ripple(), role = Role.Checkbox, onClick = onClick)
            .padding(horizontal = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Space.xs))
        }
        Text(label, style = Selects.type.labelLarge, color = content, maxLines = 1, softWrap = false)
    }
}

/** A row of chips that scrolls sideways, inset to the gutter. */
@Composable
fun ChipRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.Gutter),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/**
 * One line of controls above a page's photos: the order on the left, fading out where more chips
 * wait, and one action for everything shown on the right.
 */
@Composable
fun ToolRow(action: String?, onAction: () -> Unit, modifier: Modifier = Modifier, chips: @Composable () -> Unit = {}) {
    val scroll = rememberScrollState()
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    if (action != null && scroll.canScrollForward) {
                        val from = size.width - Space.l.toPx()
                        drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = from, endX = size.width), topLeft = Offset(from, 0f), blendMode = BlendMode.DstIn)
                    }
                }
                .horizontalScroll(scroll)
                .padding(start = Space.Gutter, end = if (action == null) Space.Gutter else Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) { chips() }
        if (action != null) SelectsButton(action, onAction, Modifier.padding(end = Space.Gutter), kind = ButtonKind.Tertiary, size = ButtonSize.S, flush = Flush.End)
    }
}

/** A chip that holds one choice of a few: it shows the choice, and a tap lists the others. */
@Composable
fun MenuChip(what: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Box(modifier) {
        Row(
            Modifier.height(36.dp).clip(Corners.Pill).background(scheme.surfaceContainerHigh).clickable(role = Role.DropdownList, onClickLabel = what) { open = true }.padding(start = Space.m, end = Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(options[selected], style = Selects.type.labelLarge, color = scheme.onSurface, maxLines = 1, softWrap = false)
            Icon(Icons.Outlined.ExpandMore, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.padding(start = Space.xxs).size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEachIndexed { i, label ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        open = false
                        onSelect(i)
                    },
                    trailingIcon = if (i == selected) ({ Icon(Icons.Outlined.Check, contentDescription = "Chosen", modifier = Modifier.size(18.dp)) }) else null,
                )
            }
        }
    }
}

/**
 * The Selects switch: Material's geometry (52x32 track, 16dp thumb off, 24dp on, 48dp touch) but
 * the "on" track is the solid accent, its thumb the opposite.
 */
@Composable
fun SelectsSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    val spec = motion(spring<Dp>(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium))
    val thumb by animateDpAsState(if (checked) 24.dp else 16.dp, spec, label = "thumb")
    val x by animateDpAsState(if (checked) 52.dp - 4.dp - 24.dp else 8.dp, spec, label = "thumbX")
    Box(
        modifier
            .minimumInteractiveComponentSize()
            .then(
                if (onCheckedChange != null)
                    Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, interactionSource = null, indication = null, onValueChange = onCheckedChange)
                else Modifier
            )
            .alpha(if (enabled) 1f else 0.38f),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(52.dp, 32.dp)
                .then(
                    if (checked) Modifier.accentFill(Corners.Pill)
                    else Modifier.clip(Corners.Pill).background(scheme.surfaceContainerHighest).border(2.dp, scheme.outline, Corners.Pill)
                )
        ) {
            Box(
                Modifier.align(Alignment.CenterStart)
                    .offset(x = x)
                    .size(thumb)
                    .clip(Corners.Pill)
                    .background(if (checked) Selects.accent.onFill else scheme.outline)
            )
        }
    }
}

/** A pill with 2-4 options and a sliding thumb. */
@Composable
fun SegmentedControl(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val dark = Selects.dark
    val reduced = rememberReducedMotion()
    BoxWithConstraints(modifier.height(36.dp).clip(Corners.Pill).background(scheme.surfaceContainerHigh).padding(3.dp)) {
        val each = maxWidth / options.size
        val x by animateDpAsState(each * selected, if (reduced) snap() else spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow), label = "thumb")
        Box(
            Modifier.offset(x = x)
                .width(each)
                .fillMaxHeight()
                .then(if (dark) Modifier else Modifier.dropShadow(Corners.Pill, Shadow(radius = 4.dp, color = Color.Black.copy(alpha = 0.10f), offset = DpOffset(0.dp, 1.dp))))
                .clip(Corners.Pill)
                .background(if (dark) scheme.surfaceContainerHighest else scheme.surface)
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            options.forEachIndexed { i, label ->
                val on = i == selected
                Box(
                    Modifier.weight(1f)
                        .fillMaxHeight()
                        .clip(Corners.Pill)
                        .selectable(on, role = Role.Tab, onClick = { onSelect(i) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = Selects.type.labelLarge,
                        color = if (on) scheme.onSurface else scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/**
 * One badge recipe: a solid fill with its ink. Keep = logo green, Going = logo red, Info = paper
 * ("Camera's pick"), all with [app.selects.mobile.ui.Logo.Ink] in both themes; OnPhoto = the photo
 * scrim with white; Neutral = grey panel with ink.
 */
enum class BadgeTone { OnPhoto, Keep, Going, Info, Neutral }

/** A small pill: Keeping / Going / a reason. Sits top-start on a photo or inline in a row. */
@Composable
fun Badge(text: String, modifier: Modifier = Modifier, tone: BadgeTone = BadgeTone.OnPhoto, icon: ImageVector? = null) {
    val scheme = MaterialTheme.colorScheme
    val colors = Selects.colors
    val (container, content) =
        when (tone) {
            BadgeTone.OnPhoto -> colors.photoScrim to colors.onPhoto
            BadgeTone.Keep -> colors.keep to colors.onKeep
            BadgeTone.Going -> colors.going to colors.onGoing
            BadgeTone.Info -> colors.info to colors.onInfo
            BadgeTone.Neutral -> scheme.surfaceContainerHighest to scheme.onSurface
        }
    Row(
        modifier.heightIn(min = 20.dp).clip(Corners.Pill).background(container).padding(horizontal = Space.xs, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(Space.xxs))
        }
        Text(text, style = Selects.type.labelMedium, color = content, maxLines = 1, softWrap = false)
    }
}

/**
 * The pill search field: 44dp (the Medium button height), surfaceContainerHigh, leading search
 * icon, placeholder, and a clear button whose slot is always reserved so the text never shifts.
 */
@Composable
fun SearchField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Search,
    onSearch: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = Selects.type.bodyLarge.copy(color = scheme.onSurface),
        cursorBrush = SolidColor(scheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = imeAction),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }, onDone = { onSearch() }),
        modifier = modifier,
        decorationBox = { inner ->
            Row(
                Modifier.fillMaxWidth().height(ButtonSize.M.height).clip(Corners.Pill).background(scheme.surfaceContainerHigh).padding(start = Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Search, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Box(Modifier.weight(1f).padding(start = Space.xs), contentAlignment = Alignment.CenterStart) {
                    if (value.text.isEmpty()) Text(placeholder, style = Selects.type.bodyLarge, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
                Box(Modifier.size(ButtonSize.M.height), contentAlignment = Alignment.Center) {
                    if (value.text.isNotEmpty())
                        Box(
                            Modifier.size(ButtonSize.M.height).clip(Corners.Pill).clickable(role = Role.Button, onClickLabel = "Clear") { onValueChange(TextFieldValue("")) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.Cancel, contentDescription = "Clear", tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                        }
                }
            }
        },
    )
}
