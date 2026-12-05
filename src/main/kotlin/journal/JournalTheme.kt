package journal

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.math.BigDecimal

internal val WinColor = Color(0xFF5CE6AF)
internal val BreakEvenColor = Color(0xFFF3C46D)
internal val WinContainer = Color(0xFF15392F)
internal val BreakEvenContainer = Color(0xFF3B301E)

private val journalColors = darkColorScheme(
    primary = Color(0xFFACB8FF),
    onPrimary = Color(0xFF212955),
    primaryContainer = Color(0xFF29365F),
    onPrimaryContainer = Color(0xFFDAE0FF),
    secondary = Color(0xFF6ED7FC),
    onSecondary = Color(0xFF073346),
    secondaryContainer = Color(0xFF173A50),
    onSecondaryContainer = Color(0xFFB9EBFF),
    tertiary = BreakEvenColor,
    onTertiary = Color(0xFF3D2A05),
    tertiaryContainer = BreakEvenContainer,
    onTertiaryContainer = Color(0xFFFFE2AA),
    error = Color(0xFFFF8E9A),
    onError = Color(0xFF4D1421),
    errorContainer = Color(0xFF432332),
    onErrorContainer = Color(0xFFFFC4CC),
    background = Color(0xFF101522),
    onBackground = Color(0xFFEAF0FD),
    surface = Color(0xFF171E2F),
    onSurface = Color(0xFFEAF0FD),
    surfaceVariant = Color(0xFF263149),
    onSurfaceVariant = Color(0xFFB4C0D8),
    outline = Color(0xFF7888A7),
    outlineVariant = Color(0xFF34415B),
    surfaceTint = Color(0xFFACB8FF),
    surfaceDim = Color(0xFF101522),
    surfaceBright = Color(0xFF303D57),
    surfaceContainerLowest = Color(0xFF0D121E),
    surfaceContainerLow = Color(0xFF171E2F),
    surfaceContainer = Color(0xFF1C2539),
    surfaceContainerHigh = Color(0xFF222D44),
    surfaceContainerHighest = Color(0xFF29364F),
    inverseSurface = Color(0xFFEAF0FD),
    inverseOnSurface = Color(0xFF222B3E),
    inversePrimary = Color(0xFF4759AA)
)

private val journalShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(9.dp),
    medium = RoundedCornerShape(13.dp),
    large = RoundedCornerShape(18.dp)
)

@Composable
internal fun JournalTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = journalColors, shapes = journalShapes, content = content)
}

@Composable
internal fun tradeOutcomeColor(pnl: BigDecimal?): Color = when (pnl?.signum()) {
    1 -> WinColor
    -1 -> MaterialTheme.colorScheme.error
    0 -> BreakEvenColor
    else -> MaterialTheme.colorScheme.onSurface
}
