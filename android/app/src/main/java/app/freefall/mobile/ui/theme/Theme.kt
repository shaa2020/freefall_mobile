package app.freefall.mobile.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import app.freefall.mobile.data.ThemeMode

/**
 * Freefall palette, taken from the macOS app (OnboardingStyle.swift / Theme.swift)
 * so both products look like one brand. Text pairs keep WCAG AA contrast.
 */
object FreefallColors {
    val Ink = Color(0xFF15171C)
    val InkDark = Color(0xFFF3F4F7)
    val Ink2 = Color(0xFF50555F)
    val Ink2Dark = Color(0xFFB4B9C4)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceDark = Color(0xFF17191F)
    val Card = Color(0xFFF6F7F9)
    val CardDark = Color(0xFF22252D)
    val CardOn = Color(0xFFFFF3EE)
    val CardOnDark = Color(0xFF3A2620)
    val Action = Color(0xFFC93C12)
    val AccentText = Color(0xFFB33A10)
    val AccentTextDark = Color(0xFFFF9A78)
    val Ok = Color(0xFF137A50)
    val OkDark = Color(0xFF4FD39A)
    val Line = Color(0xFFD5D8DE)
    val LineDark = Color(0xFF3A3E48)
    val Stratos = Color(0xFF0E1222)
    val Error = Color(0xFFB3261E)
    val ErrorDark = Color(0xFFF2B8B5)
    val Warn = Color(0xFF9A6700)
    val WarnDark = Color(0xFFE3B341)
}

private val Light = lightColorScheme(
    primary = FreefallColors.Action,
    onPrimary = Color.White,
    primaryContainer = FreefallColors.CardOn,
    onPrimaryContainer = FreefallColors.Ink,
    secondary = FreefallColors.AccentText,
    onSecondary = Color.White,
    background = FreefallColors.Surface,
    onBackground = FreefallColors.Ink,
    surface = FreefallColors.Surface,
    onSurface = FreefallColors.Ink,
    surfaceVariant = FreefallColors.Card,
    onSurfaceVariant = FreefallColors.Ink2,
    surfaceContainer = FreefallColors.Card,
    surfaceContainerHigh = Color(0xFFEDEEF1),
    outline = FreefallColors.Line,
    outlineVariant = FreefallColors.Line,
    error = FreefallColors.Error,
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
)

private val Dark = darkColorScheme(
    primary = FreefallColors.Action,
    onPrimary = Color.White,
    primaryContainer = FreefallColors.CardOnDark,
    onPrimaryContainer = FreefallColors.InkDark,
    secondary = FreefallColors.AccentTextDark,
    onSecondary = FreefallColors.Stratos,
    background = FreefallColors.Stratos,
    onBackground = FreefallColors.InkDark,
    surface = FreefallColors.SurfaceDark,
    onSurface = FreefallColors.InkDark,
    surfaceVariant = FreefallColors.CardDark,
    onSurfaceVariant = FreefallColors.Ink2Dark,
    surfaceContainer = FreefallColors.CardDark,
    surfaceContainerHigh = Color(0xFF2A2D36),
    outline = FreefallColors.LineDark,
    outlineVariant = FreefallColors.LineDark,
    error = FreefallColors.ErrorDark,
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
)

@Immutable
data class FreefallExtras(val ok: Color, val warn: Color, val accentText: Color, val sky: Brush)

val LocalFreefallExtras = staticCompositionLocalOf {
    FreefallExtras(FreefallColors.Ok, FreefallColors.Warn, FreefallColors.AccentText, Brush.verticalGradient(listOf(Color.White, Color.White)))
}

private val skyDay = Brush.verticalGradient(listOf(Color(0xFFA9C6F2), Color(0xFFD3DCEF), Color(0xFFF8D9C2), Color(0xFFF6BE9E)))
private val skyDusk = Brush.verticalGradient(listOf(Color(0xFF0E1222), Color(0xFF2B3354), Color(0xFF6B4A5E), Color(0xFFB0644A)))

private val FreefallTypography = Typography().let { t ->
    t.copy(
        displaySmall = t.displaySmall.copy(fontWeight = FontWeight.SemiBold),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = TextStyle(fontFamily = FontFamily.Default, fontSize = 16.sp, lineHeight = 24.sp),
    )
}

@Composable
fun FreefallTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val scheme: ColorScheme = if (dark) Dark else Light
    val extras = if (dark) {
        FreefallExtras(FreefallColors.OkDark, FreefallColors.WarnDark, FreefallColors.AccentTextDark, skyDusk)
    } else {
        FreefallExtras(FreefallColors.Ok, FreefallColors.Warn, FreefallColors.AccentText, skyDay)
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalFreefallExtras provides extras) {
        MaterialTheme(colorScheme = scheme, typography = FreefallTypography, content = content)
    }
}
