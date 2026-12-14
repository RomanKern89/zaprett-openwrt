package io.github.romankern89.zaprett.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.romankern89.zaprett.ui.theme.BrandBlue
import io.github.romankern89.zaprett.ui.theme.BrandTeal
import io.github.romankern89.zaprett.ui.theme.LocalStatusColors

enum class PowerState { OFF, STARTING, ON, ERROR }

/**
 * The zaprett mark: a "Z" whose diagonal is cut in two, like a packet split by the bypass.
 * Drawn on a 100×100 grid, the same geometry as the app icon and the Windows logo.
 */
@Composable
fun ZMark(modifier: Modifier, color: Color, strokeFraction: Float = 0.105f) {
    Canvas(modifier) {
        val k = size.minDimension / 100f
        val w = 100f * strokeFraction * k
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(color, Offset(x1 * k, y1 * k), Offset(x2 * k, y2 * k), strokeWidth = w, cap = StrokeCap.Round)
        line(27f, 28.5f, 73f, 28.5f)
        line(27f, 71.5f, 73f, 71.5f)
        line(70f, 31f, 54.5f, 46.5f)
        line(45.5f, 53.5f, 30f, 69f)
    }
}

/** Big round power button: gradient and glow when on, rotating arc while starting, grey when off. */
@Composable
fun PowerButton(state: PowerState, label: String, stateLabel: String, onClick: () -> Unit, size: Dp = 196.dp) {
    val status = LocalStatusColors.current
    val on = state == PowerState.ON
    val ringColor by animateColorAsState(
        when (state) {
            PowerState.ON -> status.on
            PowerState.STARTING -> MaterialTheme.colorScheme.primary
            PowerState.ERROR -> status.error
            PowerState.OFF -> MaterialTheme.colorScheme.outlineVariant
        },
        tween(400),
        label = "ring",
    )
    val glow by animateFloatAsState(if (on) 1f else 0f, tween(600, easing = FastOutSlowInEasing), label = "glow")
    val inf = rememberInfiniteTransition(label = "inf")
    val pulse by inf.animateFloat(1f, 1.06f, infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse")
    val sweep by inf.animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "sweep")
    val interaction = remember { MutableInteractionSource() }
    val offFace = MaterialTheme.colorScheme.surfaceContainerHigh

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size + 36.dp)
            .semantics {
                contentDescription = label
                stateDescription = stateLabel
            },
    ) {
        // soft halo
        Canvas(Modifier.size(size + 36.dp).scale(if (on) pulse else 1f)) {
            if (glow > 0f) {
                drawCircle(
                    Brush.radialGradient(listOf(status.on.copy(alpha = 0.28f * glow), Color.Transparent)),
                    radius = this.size.minDimension / 2f,
                )
            }
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(
                    if (state == PowerState.ON || state == PowerState.STARTING) {
                        Brush.linearGradient(listOf(BrandTeal, BrandBlue))
                    } else {
                        Brush.linearGradient(listOf(offFace, offFace))
                    },
                )
                .clickable(interaction, ripple(bounded = true), role = Role.Switch, onClick = onClick),
        ) {
            ZMark(
                Modifier.size(size * 0.52f),
                if (state == PowerState.ON || state == PowerState.STARTING) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Canvas(Modifier.size(size + 14.dp)) {
            val stroke = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
            if (state == PowerState.STARTING) {
                drawArc(ringColor, sweep, 90f, false, style = stroke)
            } else {
                drawCircle(ringColor, style = Stroke(width = 3.dp.toPx()))
            }
        }
    }
}

@Composable
fun SectionCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    val shape = RoundedCornerShape(20.dp)
    if (onClick != null) {
        Card(onClick = onClick, modifier = modifier.fillMaxWidth(), shape = shape, colors = colors) { Box(Modifier.padding(16.dp)) { content() } }
    } else {
        Card(modifier = modifier.fillMaxWidth(), shape = shape, colors = colors) { Box(Modifier.padding(16.dp)) { content() } }
    }
}

@Composable
fun IconBadge(icon: ImageVector, tint: Color, background: Color, size: Dp = 40.dp) {
    Surface(shape = RoundedCornerShape(12.dp), color = background, modifier = Modifier.size(size)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.55f)) }
    }
}

@Composable
fun ListRow(icon: ImageVector, title: String, subtitle: String?, trailing: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        IconBadge(icon, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (!subtitle.isNullOrEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing?.invoke()
    }
}

@Composable
fun StatusPill(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = 0.14f)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, color = color, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 4.dp, top = 8.dp, bottom = 4.dp),
    )
}

@Suppress("unused")
private val spacing = Arrangement.spacedBy(12.dp)
