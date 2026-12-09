package com.jamman.horizonx.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.jamman.horizonx.data.Accent
import com.jamman.horizonx.data.ThemeMode

// HorizonX 1.0 brand palette: neutral charcoal surfaces with a dark red
// accent. The green/blue/amber constants stay for status indicators.
val BeerGreen = Color(0xFF27C45A)
val BeerGreenDim = Color(0xFF1B8F41)
val BeerGreenSoft = Color(0xFF123A22)
val BeerBackground = Color(0xFF121214)
val BeerCard = Color(0xFF1B1B1F)
val BeerCardHigh = Color(0xFF232329)
val BeerOutline = Color(0xFF3A3A42)
val BeerText = Color(0xFFECECEE)
val BeerTextDim = Color(0xFFB0AEB4)
val BeerAmber = Color(0xFFF0B85A)
val BeerRed = Color(0xFFE4675F)
val BeerBlue = Color(0xFF6FB3E0)

private val DarkBackground = BeerBackground
private val DarkSurface = Color(0xFF17171A)
private val DarkSurfaceLow = BeerCard
private val DarkSurfaceHigh = BeerCardHigh
private val DarkOutline = BeerOutline
private val DarkOnSurface = BeerText
private val DarkOnVariant = BeerTextDim

private data class AccentColors(
    val darkPrimary: Color,
    val darkOnPrimary: Color,
    val darkContainer: Color,
    val darkOnContainer: Color,
    val lightPrimary: Color,
    val lightContainer: Color,
    val lightOnContainer: Color,
)

private fun accentColors(accent: Accent): AccentColors = when (accent) {
    Accent.CRIMSON -> AccentColors(
        darkPrimary = Color(0xFFC62828),
        darkOnPrimary = Color(0xFFFFFFFF),
        darkContainer = Color(0xFF4A0E0E),
        darkOnContainer = Color(0xFFFFDAD6),
        lightPrimary = Color(0xFFB3261E),
        lightContainer = Color(0xFFFFDAD6),
        lightOnContainer = Color(0xFF410001),
    )
    Accent.GREEN -> AccentColors(
        darkPrimary = BeerGreen,
        darkOnPrimary = Color(0xFF04150A),
        darkContainer = BeerGreenSoft,
        darkOnContainer = Color(0xFFC9F6D9),
        lightPrimary = Color(0xFF146B34),
        lightContainer = Color(0xFFC9F6D9),
        lightOnContainer = Color(0xFF00210F),
    )
    Accent.MAGENTA -> AccentColors(
        darkPrimary = Color(0xFFFF6FB5),
        darkOnPrimary = Color(0xFF04150A),
        darkContainer = Color(0xFF5C1139),
        darkOnContainer = Color(0xFFFFD9E8),
        lightPrimary = Color(0xFFB0005B),
        lightContainer = Color(0xFFFFD9E8),
        lightOnContainer = Color(0xFF3A0022),
    )
    Accent.BLUE -> AccentColors(
        darkPrimary = Color(0xFF8CC7FF),
        darkOnPrimary = Color(0xFF04150A),
        darkContainer = Color(0xFF004C71),
        darkOnContainer = Color(0xFFCDE5FF),
        lightPrimary = Color(0xFF00639B),
        lightContainer = Color(0xFFCDE5FF),
        lightOnContainer = Color(0xFF001D31),
    )
    Accent.ORANGE -> AccentColors(
        darkPrimary = Color(0xFFFFB066),
        darkOnPrimary = Color(0xFF04150A),
        darkContainer = Color(0xFF6A3200),
        darkOnContainer = Color(0xFFFFDCC2),
        lightPrimary = Color(0xFFA34F00),
        lightContainer = Color(0xFFFFDCC2),
        lightOnContainer = Color(0xFF351000),
    )
    Accent.DYNAMIC -> accentColors(Accent.CRIMSON)
}

@Composable
fun RootbeerTheme(
    mode: ThemeMode,
    accent: Accent,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val context = LocalContext.current
    val scheme = if (accent == Accent.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        val a = accentColors(accent)
        if (dark) {
            darkColorScheme(
                primary = a.darkPrimary,
                onPrimary = a.darkOnPrimary,
                primaryContainer = a.darkContainer,
                onPrimaryContainer = a.darkOnContainer,
                secondary = a.darkPrimary.copy(alpha = 0.80f),
                onSecondary = a.darkOnPrimary,
                secondaryContainer = DarkSurfaceHigh,
                onSecondaryContainer = DarkOnSurface,
                tertiary = BeerAmber,
                background = DarkBackground,
                onBackground = DarkOnSurface,
                surface = DarkSurface,
                onSurface = DarkOnSurface,
                surfaceVariant = DarkSurfaceHigh,
                onSurfaceVariant = DarkOnVariant,
                surfaceContainerLowest = Color(0xFF0D0D0F),
                surfaceContainerLow = DarkSurfaceLow,
                surfaceContainer = Color(0xFF1F1F23),
                surfaceContainerHigh = DarkSurfaceHigh,
                surfaceContainerHighest = Color(0xFF2A2A30),
                outline = Color(0xFF4C4C55),
                outlineVariant = DarkOutline,
                error = BeerRed,
                onError = Color(0xFF2A0A08),
            )
        } else {
            lightColorScheme(
                primary = a.lightPrimary,
                onPrimary = Color.White,
                primaryContainer = a.lightContainer,
                onPrimaryContainer = a.lightOnContainer,
                secondary = a.lightPrimary,
                tertiary = Color(0xFF7A5200),
                background = Color(0xFFF7F6F7),
                onBackground = Color(0xFF1A1A1C),
                surface = Color(0xFFFCFBFC),
                onSurface = Color(0xFF1A1A1C),
                surfaceVariant = Color(0xFFE7E4E6),
                onSurfaceVariant = Color(0xFF4A464A),
                surfaceContainerLow = Color(0xFFF2EFF1),
                surfaceContainerHigh = Color(0xFFE9E6E8),
                outline = Color(0xFF7C777C),
                outlineVariant = Color(0xFFD3CFD2),
                error = Color(0xFFB3261E),
            )
        }
    }

    MaterialTheme(colorScheme = scheme, content = content)
}
