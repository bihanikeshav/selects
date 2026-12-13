package app.selects.mobile.ui.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.selects.mobile.ui.Corners
import app.selects.mobile.ui.Motion
import app.selects.mobile.ui.Selects
import app.selects.mobile.ui.Space

/**
 * Primary: solid white in dark, black in light (one per screen). Secondary: tonal grey. Tertiary:
 * text, an action that does something here ("Tick all", "Undo"). Link: silver text, an action that
 * goes somewhere or shows more ("See all", "Show all"). Quiet: neutral text only (ink, no accent),
 * for the least important answer beside grey ones. Going: red, only for a choice that is made and
 * says something will go ("Rejected").
 */
enum class ButtonKind { Primary, Secondary, Going, Tertiary, Link, Quiet }

/**
 * Which edge of a Tertiary (text) button lines its text up with the content edge (the gutter or a
 * panel's padding). Its own 12dp padding then sits outside that edge, so the touch target stays.
 */
enum class Flush { None, Start, End }

/** Fixed heights: buttons never grow with their label, and labels never wrap. */
enum class ButtonSize(val height: Dp, val padding: Dp, val icon: Dp) {
    L(52.dp, 24.dp, 20.dp),
    M(44.dp, 20.dp, 20.dp),
    S(36.dp, 16.dp, 18.dp),
}

/** Scale 0.97 while pressed (cards and buttons). Snaps when animations are off. */
@Composable
fun pressScale(source: MutableInteractionSource): Float {
    val pressed by source.collectIsPressedAsState()
    val reduced = rememberReducedMotion()
    val target = if (pressed && !reduced) Motion.PressScale else 1f
    return animateFloatAsState(target, spring(stiffness = 600f), label = "press").value
}

@Composable
fun SelectsButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Primary,
    size: ButtonSize = ButtonSize.M,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    contentDescription: String? = null,
    /** Tertiary and Link only: line the text (not the padding) up with the start or end edge. */
    flush: Flush = Flush.None,
) {
    val scheme = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    val (container, content) =
        when (kind) {
            ButtonKind.Primary -> Selects.accent.fill to Selects.accent.onFill
            ButtonKind.Secondary -> scheme.surfaceContainerHighest to scheme.onSurface
            ButtonKind.Going -> Selects.colors.going to Selects.colors.onGoing
            ButtonKind.Tertiary -> Color.Transparent to Selects.accent.text
            ButtonKind.Link -> Color.Transparent to Selects.colors.link
            ButtonKind.Quiet -> Color.Transparent to scheme.onSurface
        }
    val textOnly = kind == ButtonKind.Tertiary || kind == ButtonKind.Link || kind == ButtonKind.Quiet
    val shownContainer = if (!enabled && !textOnly) scheme.onSurface.copy(alpha = 0.10f) else container
    val shownContent = if (!enabled) scheme.onSurface.copy(alpha = 0.38f) else content
    val label = if (size == ButtonSize.L) Selects.type.titleMedium else Selects.type.labelLarge
    val padding = if (textOnly) Space.s else size.padding
    val shift =
        when {
            kind != ButtonKind.Tertiary && kind != ButtonKind.Link -> 0.dp
            flush == Flush.Start -> -Space.s
            flush == Flush.End -> Space.s
            else -> 0.dp
        }
    Box(
        modifier
            .offset(x = shift)
            .then(if (size == ButtonSize.S) Modifier.minimumInteractiveComponentSize() else Modifier)
            .height(size.height)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(Corners.Pill)
            .background(shownContainer)
            .clickable(interactionSource = source, indication = ripple(color = content), enabled = enabled, role = Role.Button, onClickLabel = contentDescription, onClick = onClick)
            .padding(horizontal = padding),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = shownContent, modifier = Modifier.size(size.icon))
                Spacer(Modifier.width(Space.xs))
            }
            Text(text, style = label, color = shownContent, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * A round icon-only button (48dp touch). [filled] gives it a tonal grey disc. [size] is 48dp by
 * default; 52dp to sit beside Large buttons in an action bar.
 */
@Composable
fun SelectsIconButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier, filled: Boolean = false, size: Dp = 48.dp, tint: Color = MaterialTheme.colorScheme.onSurface) {
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    Box(
        modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(Corners.Pill)
            .then(if (filled) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest) else Modifier)
            .clickable(interactionSource = source, indication = ripple(), role = Role.Button, onClickLabel = contentDescription, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(24.dp))
    }
}
