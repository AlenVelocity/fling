package dev.fling.app.ui

import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Text in Fling's font. A thin wrapper so call sites stay short. */
@Composable
fun Label(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    align: TextAlign = TextAlign.Start,
    maxLines: Int = Int.MAX_VALUE,
) {
    BasicText(
        text = text,
        style = style.copy(color = color, textAlign = align),
        modifier = modifier,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * Makes something pressable the Fling way: it shrinks a little under the
 * finger and springs back, instead of flashing a ripple.
 */
@Composable
fun Modifier.pressable(
    enabled: Boolean = true,
    role: Role = Role.Button,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        // A stiff spring answers the finger at once and can be interrupted.
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 900f),
        label = "press",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(interactionSource = source, indication = null, enabled = enabled, role = role, onClick = onClick)
}

/**
 * The one filled button on a screen. [compact] trims the side padding for
 * rows that have to fit four choices on the Fold's cover screen.
 */
@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, compact: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .pressable(onClick = onClick)
            .defaultMinSize(minHeight = 52.dp)
            .clip(CircleShape)
            .background(colors.ink)
            .padding(horizontal = if (compact) 20.dp else 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(text, Type.label, colors.field, maxLines = 1)
    }
}

/** A button with an outline, for the second choice next to a primary one. */
@Composable
fun OutlineButton(text: String, modifier: Modifier = Modifier, compact: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .pressable(onClick = onClick)
            .defaultMinSize(minHeight = 52.dp)
            .clip(CircleShape)
            .border(2.dp, colors.ink, CircleShape)
            .padding(horizontal = if (compact) 20.dp else 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(text, Type.label, colors.ink, maxLines = 1)
    }
}

/** A plain-text button. The padding only makes it easier to hit. */
@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .pressable(onClick = onClick)
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(text, Type.small, colors.inkSoft, maxLines = 1)
    }
}

/**
 * True when the person has switched animations off in Android's settings.
 * Fling then moves cards straight to where they are going.
 */
@Composable
fun reducedMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}
