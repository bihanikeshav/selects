package app.selects.mobile.ui.design

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import app.selects.mobile.ui.Selects

/*
 * The accent as a surface (docs/design/glass-system.md, "Colour jobs"). Flat solid colour only: no
 * gradient, sheen, rim or coloured shadow.
 *  - accentFill: white in dark, black in light (Primary button, Switch on, selected chip, ticks), the opposite on top.
 *  - accentTint: the same at low alpha (the selected tab's pill).
 * Text, icons, links, focus and rings use the solid Selects.accent.text instead.
 */

/** A filled accent surface clipped to [shape]: white in dark, black in light. Put Selects.accent.onFill on it. */
@Composable
fun Modifier.accentFill(shape: Shape): Modifier = clip(shape).background(Selects.accent.fill)

/** The accent at low alpha, under the selected tab, clipped to [shape]. */
@Composable
fun Modifier.accentTint(shape: Shape): Modifier = clip(shape).background(Selects.accent.tint)
