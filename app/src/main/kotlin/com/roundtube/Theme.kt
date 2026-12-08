package com.roundtube

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

val Accent = Color(0xFFFF0033)
val Raised = Color(0xFF272727)
val Muted = Color(0xFFAAAAAA)

private val Colors = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    background = Color(0xFF0F0F0F),
    onBackground = Color(0xFFF1F1F1),
    surface = Color(0xFF0F0F0F),
    onSurface = Color(0xFFF1F1F1),
    surfaceVariant = Raised,
    onSurfaceVariant = Muted,
    surfaceContainer = Color(0xFF212121),
    surfaceContainerHigh = Color(0xFF212121),
    surfaceContainerHighest = Raised,
    outline = Color(0xFF3F3F3F),
    error = Color(0xFFFF6B6B),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Colors, content = content)

/** Rounded button used for filters and actions: white when [selected], dark grey otherwise. */
@Composable
fun Pill(text: String, selected: Boolean = false, icon: ImageVector? = null, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = if (selected) Color.White else Raised,
        contentColor = if (selected) Color.Black else Color.White,
    ) {
        Row(
            Modifier.heightIn(min = 40.dp).padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(18.dp)) }
            Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/** Icons the basic Material set lacks. */
object AppIcons {
    val Download = vector {
        moveTo(11f, 4f); horizontalLineToRelative(2f); verticalLineToRelative(8f); horizontalLineToRelative(3f)
        lineToRelative(-4f, 4f); lineToRelative(-4f, -4f); horizontalLineToRelative(3f); close()
        moveTo(5f, 18f); horizontalLineToRelative(14f); verticalLineToRelative(2f); horizontalLineToRelative(-14f); close()
    }
    val Subscriptions = vector(evenOdd = true) {
        moveTo(6f, 3f); horizontalLineToRelative(12f); verticalLineToRelative(1.5f); horizontalLineToRelative(-12f); close()
        moveTo(4f, 6.5f); horizontalLineToRelative(16f); verticalLineToRelative(1.5f); horizontalLineToRelative(-16f); close()
        moveTo(3f, 10f); horizontalLineToRelative(18f); verticalLineToRelative(11f); horizontalLineToRelative(-18f); close()
        moveTo(10f, 12.5f); lineToRelative(5.5f, 3f); lineToRelative(-5.5f, 3f); close()
    }
    val History = vector {
        moveTo(13f, 3f); curveToRelative(-4.97f, 0f, -9f, 4.03f, -9f, 9f); horizontalLineTo(1f)
        lineToRelative(3.89f, 3.89f); lineToRelative(0.07f, 0.14f); lineTo(9f, 12f); horizontalLineTo(6f)
        curveToRelative(0f, -3.87f, 3.13f, -7f, 7f, -7f); reflectiveCurveToRelative(7f, 3.13f, 7f, 7f)
        reflectiveCurveToRelative(-3.13f, 7f, -7f, 7f); curveToRelative(-1.93f, 0f, -3.68f, -0.79f, -4.94f, -2.06f)
        lineToRelative(-1.42f, 1.42f); curveTo(8.27f, 19.99f, 10.51f, 21f, 13f, 21f)
        curveToRelative(4.97f, 0f, 9f, -4.03f, 9f, -9f); reflectiveCurveToRelative(-4.03f, -9f, -9f, -9f); close()
        moveTo(12f, 8f); verticalLineToRelative(5f); lineToRelative(4.28f, 2.54f); lineToRelative(0.72f, -1.21f)
        lineToRelative(-3.5f, -2.08f); verticalLineTo(8f); close()
    }
    val Mic = vector {
        moveTo(12f, 14f); curveToRelative(1.66f, 0f, 3f, -1.34f, 3f, -3f); verticalLineTo(5f)
        curveToRelative(0f, -1.66f, -1.34f, -3f, -3f, -3f); reflectiveCurveTo(9f, 3.34f, 9f, 5f); verticalLineToRelative(6f)
        curveToRelative(0f, 1.66f, 1.34f, 3f, 3f, 3f); close()
        moveTo(17.3f, 11f); curveToRelative(0f, 3f, -2.54f, 5.1f, -5.3f, 5.1f); reflectiveCurveTo(6.7f, 14f, 6.7f, 11f)
        horizontalLineTo(5f); curveToRelative(0f, 3.41f, 2.72f, 6.23f, 6f, 6.72f); verticalLineTo(21f)
        horizontalLineToRelative(2f); verticalLineToRelative(-3.28f); curveToRelative(3.28f, -0.48f, 6f, -3.3f, 6f, -6.72f)
        close()
    }
    val Pause = vector {
        moveTo(6f, 5f); horizontalLineToRelative(4f); verticalLineToRelative(14f); horizontalLineToRelative(-4f); close()
        moveTo(14f, 5f); horizontalLineToRelative(4f); verticalLineToRelative(14f); horizontalLineToRelative(-4f); close()
    }

    private fun vector(evenOdd: Boolean = false, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .apply {
                path(
                    fill = SolidColor(Color.Black),
                    pathFillType = if (evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
                    pathBuilder = block,
                )
            }
            .build()
}
