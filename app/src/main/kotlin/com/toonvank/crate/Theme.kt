@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

// One variable font file each: the weight has to be asked for. Unbounded is the display face
// (geometric, slightly retro-futurist, with Cyrillic); Onest is the text face (calm, Cyrillic).
@OptIn(ExperimentalTextApi::class)
private fun unbounded(w: FontWeight) = Font(R.font.unbounded, w, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight)))
@OptIn(ExperimentalTextApi::class)
private fun onest(w: FontWeight) = Font(R.font.onest, w, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight)))
val Unbounded = FontFamily(
    unbounded(FontWeight.Normal), unbounded(FontWeight.Medium), unbounded(FontWeight.SemiBold), unbounded(FontWeight.Bold),
)
val Onest = FontFamily(
    onest(FontWeight.Normal), onest(FontWeight.Medium), onest(FontWeight.SemiBold), onest(FontWeight.Bold),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFC6F05A), onPrimary = Color(0xFF243600), primaryContainer = Color(0xFF364E00), onPrimaryContainer = Color(0xFFD5FF6B),
    secondaryContainer = Color(0xFF3F4A2D), onSecondaryContainer = Color(0xFFDBE7C2),
    tertiary = Color(0xFFFFB59B), tertiaryContainer = Color(0xFF723523), onTertiaryContainer = Color(0xFFFFDBCF),
    background = Color(0xFF121410), surface = Color(0xFF121410), surfaceContainerLow = Color(0xFF1A1D17), surfaceContainer = Color(0xFF1E211A),
    surfaceContainerHigh = Color(0xFF292C24), surfaceContainerHighest = Color(0xFF34372E),
)
private val Light = lightColorScheme(
    primary = Color(0xFF486800), primaryContainer = Color(0xFFC6F05A), onPrimaryContainer = Color(0xFF131F00),
    tertiary = Color(0xFF8F4C37), tertiaryContainer = Color(0xFFFFDBCF),
)

/**
 * The app colours. Dark is the default ([mode] = DARK); Material You (the phone's wallpaper palette)
 * is an option and off by default, so the dark palette is not replaced by the system's.
 */
@Composable
fun CrateTheme(mode: ThemeMode = ThemeMode.DARK, materialYou: Boolean = false, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val c = LocalContext.current
    val scheme = when {
        materialYou && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(c) else dynamicLightColorScheme(c)
        dark -> Dark
        else -> Light
    }
    val t = Typography()
    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        typography = t.copy(
            displayLarge = t.displayLarge.copy(fontFamily = Unbounded, fontWeight = FontWeight.Bold),
            displayMedium = t.displayMedium.copy(fontFamily = Unbounded, fontWeight = FontWeight.Bold),
            displaySmall = t.displaySmall.copy(fontFamily = Unbounded, fontWeight = FontWeight.Bold),
            headlineLarge = t.headlineLarge.copy(fontFamily = Unbounded, fontWeight = FontWeight.Bold),
            headlineMedium = t.headlineMedium.copy(fontFamily = Unbounded, fontWeight = FontWeight.Bold),
            headlineSmall = t.headlineSmall.copy(fontFamily = Unbounded, fontWeight = FontWeight.Bold),
            titleLarge = t.titleLarge.copy(fontFamily = Unbounded, fontWeight = FontWeight.Bold),
            titleMedium = t.titleMedium.copy(fontFamily = Unbounded, fontWeight = FontWeight.SemiBold),
            titleSmall = t.titleSmall.copy(fontFamily = Unbounded, fontWeight = FontWeight.Medium),
            bodyLarge = t.bodyLarge.copy(fontFamily = Onest),
            bodyMedium = t.bodyMedium.copy(fontFamily = Onest),
            bodySmall = t.bodySmall.copy(fontFamily = Onest),
            labelLarge = t.labelLarge.copy(fontFamily = Onest, fontWeight = FontWeight.Medium),
            labelMedium = t.labelMedium.copy(fontFamily = Onest, fontWeight = FontWeight.Medium),
            labelSmall = t.labelSmall.copy(fontFamily = Onest, fontWeight = FontWeight.Medium),
        ),
        content = content,
    )
}
