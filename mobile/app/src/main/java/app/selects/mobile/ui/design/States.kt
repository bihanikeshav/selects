package app.selects.mobile.ui.design

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.selects.mobile.ui.Corners
import app.selects.mobile.ui.Selects
import app.selects.mobile.ui.Space

/**
 * Nothing here yet: an icon, a title, one line of body, one action. Left-aligned on the gutter like
 * everything else.
 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.l)) {
        // The one icon that keeps a disc: an empty state's mark, not a row.
        Box(Modifier.size(48.dp).clip(Corners.Pill).background(scheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
        }
        Text(title, style = Selects.type.titleLarge, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = Space.m))
        Text(body, style = Selects.type.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xxs))
        if (action != null && onAction != null)
            SelectsButton(action, onAction, kind = ButtonKind.Secondary, size = ButtonSize.M, modifier = Modifier.padding(top = Space.m))
    }
}

/** A quiet pulse for skeletons (still when animations are off). */
@Composable
private fun skeletonAlpha(): Float {
    if (rememberReducedMotion()) return 1f
    val pulse = rememberInfiniteTransition(label = "skeleton")
    val a by pulse.animateFloat(0.55f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "skeleton")
    return a
}

/** A placeholder block with the final geometry, so real content swaps in without moving. */
@Composable
fun SkeletonBlock(modifier: Modifier = Modifier, shape: Shape = Corners.Card) {
    val a = skeletonAlpha()
    Box(modifier.graphicsLayer { alpha = a }.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh))
}

/** A placeholder for one line of [style]: the line's exact height, a bar inside it. */
@Composable
fun SkeletonLine(style: TextStyle, widthFraction: Float = 1f, modifier: Modifier = Modifier) {
    val line = lineHeight(style)
    Box(modifier.fillMaxWidth(widthFraction).height(line), contentAlignment = Alignment.CenterStart) {
        SkeletonBlock(Modifier.fillMaxWidth().fillMaxHeight(0.6f), Corners.Pill)
    }
}

/** A carousel's worth of placeholders: same width, aspect and gaps as the real one. */
@Composable
fun SkeletonCarousel(itemWidth: Dp, aspect: Float, count: Int = 4, modifier: Modifier = Modifier, captionLines: Int = 0) {
    Row(modifier.fillMaxWidth().padding(start = Space.Gutter), horizontalArrangement = Arrangement.spacedBy(Space.Carousel)) {
        repeat(count) {
            Column(Modifier.width(itemWidth)) {
                SkeletonBlock(Modifier.fillMaxWidth().aspectRatio(aspect))
                if (captionLines > 0) {
                    Box(Modifier.height(Space.xs))
                    repeat(captionLines) { i -> SkeletonLine(Selects.type.labelMedium, if (i == captionLines - 1) 0.6f else 1f) }
                }
            }
        }
    }
}

/** The height one line of [style] takes, at the current font scale. */
@Composable
fun lineHeight(style: TextStyle): Dp = with(LocalDensity.current) { style.lineHeight.toDp() }
