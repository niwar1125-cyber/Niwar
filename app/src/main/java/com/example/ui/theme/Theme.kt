package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = EmeraldMint,
    onPrimary = EmeraldDeep,
    primaryContainer = EmeraldContainer,
    onPrimaryContainer = TextPrimary,
    secondary = ElectricBlue,
    onSecondary = ElectricBlueDeep,
    secondaryContainer = ElectricBlueContainer,
    onSecondaryContainer = TextPrimary,
    tertiary = AmberWarning,
    onTertiary = SlateVoid,
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = AmberWarning,
    background = SlateVoid,
    onBackground = TextPrimary,
    surface = SlatePanel,
    onSurface = TextPrimary,
    surfaceVariant = SlateElevated,
    onSurfaceVariant = TextSecondary,
    outline = SlateBorder,
    outlineVariant = SlateBorder,
    error = CoralError,
    onError = SlateVoid,
    errorContainer = CoralContainer,
    onErrorContainer = CoralError,
)

private val LightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightSurface,
    primaryContainer = EmeraldMint.copy(alpha = 0.22f),
    onPrimaryContainer = LightTextPrimary,
    secondary = LightSecondary,
    onSecondary = LightSurface,
    secondaryContainer = ElectricBlue.copy(alpha = 0.20f),
    onSecondaryContainer = LightTextPrimary,
    tertiary = AmberWarning,
    onTertiary = LightTextPrimary,
    background = LightBg,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightTextSecondary,
    outline = LightOutline,
    error = CoralError,
    onError = LightSurface,
)

val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun AIModTranslatorTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    fontScale: Float = 1.0f,
    layoutDirection: LayoutDirection = LayoutDirection.Rtl,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = scaledTypography(fontScale),
            shapes = AppShapes,
            content = content,
        )
    }
}
