package com.novelai.assistant.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.novelai.assistant.data.prefs.AppAccentColor
import com.novelai.assistant.ui.components.ProvideAdaptiveMetrics

private data class AccentPaletteSpec(
    val lightPrimary: Color,
    val lightOnPrimary: Color,
    val lightContainer: Color,
    val lightOnContainer: Color,
    val lightSecondary: Color,
    val lightSecondaryContainer: Color,
    val lightOnSecondaryContainer: Color,
    val lightTertiary: Color,
    val lightTertiaryContainer: Color,
    val darkPrimary: Color,
    val darkOnPrimary: Color,
    val darkContainer: Color,
    val darkOnContainer: Color,
    val darkSecondary: Color,
    val darkSecondaryContainer: Color,
    val darkOnSecondaryContainer: Color,
    val darkTertiary: Color,
    val darkTertiaryContainer: Color
)

private fun accentSpec(accent: AppAccentColor): AccentPaletteSpec = when (accent) {
    AppAccentColor.INDIGO -> AccentPaletteSpec(
        lightPrimary = Color(0xFF5E5CE6),
        lightOnPrimary = Color.White,
        lightContainer = Color(0xFFE5E4FF),
        lightOnContainer = Color(0xFF1C1A6E),
        lightSecondary = Color(0xFF4E7E8C),
        lightSecondaryContainer = Color(0xFFD6EBF0),
        lightOnSecondaryContainer = Color(0xFF12333B),
        lightTertiary = Color(0xFFB0578D),
        lightTertiaryContainer = Color(0xFFFBDFEF),
        darkPrimary = Color(0xFF8C8AFF),
        darkOnPrimary = Color(0xFF0E0D33),
        darkContainer = Color(0xFF2A2866),
        darkOnContainer = Color(0xFFE5E4FF),
        darkSecondary = Color(0xFF8AC5D4),
        darkSecondaryContainer = Color(0xFF2A4A53),
        darkOnSecondaryContainer = Color(0xFFD6EBF0),
        darkTertiary = Color(0xFFEDA0C8),
        darkTertiaryContainer = Color(0xFF6E3156)
    )
    AppAccentColor.OCEAN -> AccentPaletteSpec(
        lightPrimary = Color(0xFF0A84FF),
        lightOnPrimary = Color.White,
        lightContainer = Color(0xFFDCEEFF),
        lightOnContainer = Color(0xFF082D59),
        lightSecondary = Color(0xFF3E7FA6),
        lightSecondaryContainer = Color(0xFFD8EDF7),
        lightOnSecondaryContainer = Color(0xFF103145),
        lightTertiary = Color(0xFF5C6CE0),
        lightTertiaryContainer = Color(0xFFE2E5FC),
        darkPrimary = Color(0xFF64B5FF),
        darkOnPrimary = Color(0xFF06213D),
        darkContainer = Color(0xFF153D69),
        darkOnContainer = Color(0xFFDCEEFF),
        darkSecondary = Color(0xFF82C4E8),
        darkSecondaryContainer = Color(0xFF1F4257),
        darkOnSecondaryContainer = Color(0xFFD8EDF7),
        darkTertiary = Color(0xFF9EA9FF),
        darkTertiaryContainer = Color(0xFF2E3878)
    )
    AppAccentColor.EMERALD -> AccentPaletteSpec(
        lightPrimary = Color(0xFF1B8A61),
        lightOnPrimary = Color.White,
        lightContainer = Color(0xFFD7F4E6),
        lightOnContainer = Color(0xFF0B3B28),
        lightSecondary = Color(0xFF3B7F79),
        lightSecondaryContainer = Color(0xFFD6EFEA),
        lightOnSecondaryContainer = Color(0xFF123633),
        lightTertiary = Color(0xFF4C7D9D),
        lightTertiaryContainer = Color(0xFFDDEBF4),
        darkPrimary = Color(0xFF52DFA9),
        darkOnPrimary = Color(0xFF082E20),
        darkContainer = Color(0xFF174E39),
        darkOnContainer = Color(0xFFD7F4E6),
        darkSecondary = Color(0xFF7FD1C8),
        darkSecondaryContainer = Color(0xFF1F4B47),
        darkOnSecondaryContainer = Color(0xFFD6EFEA),
        darkTertiary = Color(0xFF8EC2E6),
        darkTertiaryContainer = Color(0xFF274459)
    )
    AppAccentColor.TEAL -> AccentPaletteSpec(
        lightPrimary = Color(0xFF0E8E94),
        lightOnPrimary = Color.White,
        lightContainer = Color(0xFFD4F2F3),
        lightOnContainer = Color(0xFF08383B),
        lightSecondary = Color(0xFF3F7E9B),
        lightSecondaryContainer = Color(0xFFD7ECF6),
        lightOnSecondaryContainer = Color(0xFF123242),
        lightTertiary = Color(0xFF6D74C4),
        lightTertiaryContainer = Color(0xFFE5E7FA),
        darkPrimary = Color(0xFF52DCE2),
        darkOnPrimary = Color(0xFF072E30),
        darkContainer = Color(0xFF144E52),
        darkOnContainer = Color(0xFFD4F2F3),
        darkSecondary = Color(0xFF83C2E0),
        darkSecondaryContainer = Color(0xFF214659),
        darkOnSecondaryContainer = Color(0xFFD7ECF6),
        darkTertiary = Color(0xFFA7ADF5),
        darkTertiaryContainer = Color(0xFF33396E)
    )
    AppAccentColor.AMBER -> AccentPaletteSpec(
        lightPrimary = Color(0xFFC86A06),
        lightOnPrimary = Color.White,
        lightContainer = Color(0xFFFCEAD2),
        lightOnContainer = Color(0xFF4A2503),
        lightSecondary = Color(0xFF946848),
        lightSecondaryContainer = Color(0xFFF4E6DC),
        lightOnSecondaryContainer = Color(0xFF3A2415),
        lightTertiary = Color(0xFFB35D6D),
        lightTertiaryContainer = Color(0xFFF9E0E5),
        darkPrimary = Color(0xFFFFB84D),
        darkOnPrimary = Color(0xFF381E00),
        darkContainer = Color(0xFF5C3508),
        darkOnContainer = Color(0xFFFCEAD2),
        darkSecondary = Color(0xFFE0B492),
        darkSecondaryContainer = Color(0xFF523824),
        darkOnSecondaryContainer = Color(0xFFF4E6DC),
        darkTertiary = Color(0xFFF09EAE),
        darkTertiaryContainer = Color(0xFF612B36)
    )
    AppAccentColor.ROSE -> AccentPaletteSpec(
        lightPrimary = Color(0xFFD8436E),
        lightOnPrimary = Color.White,
        lightContainer = Color(0xFFFEE0E9),
        lightOnContainer = Color(0xFF4E0E23),
        lightSecondary = Color(0xFF8E6385),
        lightSecondaryContainer = Color(0xFFF2E2EE),
        lightOnSecondaryContainer = Color(0xFF3A2035),
        lightTertiary = Color(0xFF6A6EC9),
        lightTertiaryContainer = Color(0xFFE4E5FA),
        darkPrimary = Color(0xFFFF82A4),
        darkOnPrimary = Color(0xFF3D0919),
        darkContainer = Color(0xFF631E34),
        darkOnContainer = Color(0xFFFEE0E9),
        darkSecondary = Color(0xFFD8AAD0),
        darkSecondaryContainer = Color(0xFF4F3449),
        darkOnSecondaryContainer = Color(0xFFF2E2EE),
        darkTertiary = Color(0xFFA6AAFA),
        darkTertiaryContainer = Color(0xFF34376E)
    )
    AppAccentColor.CRIMSON -> AccentPaletteSpec(
        lightPrimary = Color(0xFFC63D3D),
        lightOnPrimary = Color.White,
        lightContainer = Color(0xFFFCE0E0),
        lightOnContainer = Color(0xFF4B0F0F),
        lightSecondary = Color(0xFF91655B),
        lightSecondaryContainer = Color(0xFFF3E4E0),
        lightOnSecondaryContainer = Color(0xFF3D221D),
        lightTertiary = Color(0xFFA5638B),
        lightTertiaryContainer = Color(0xFFF6E2EE),
        darkPrimary = Color(0xFFFF8282),
        darkOnPrimary = Color(0xFF3D0B0B),
        darkContainer = Color(0xFF631E1E),
        darkOnContainer = Color(0xFFFCE0E0),
        darkSecondary = Color(0xFFE0B0A6),
        darkSecondaryContainer = Color(0xFF52342F),
        darkOnSecondaryContainer = Color(0xFFF3E4E0),
        darkTertiary = Color(0xFFE4A3CA),
        darkTertiaryContainer = Color(0xFF5C2F4A)
    )
    AppAccentColor.SLATE -> AccentPaletteSpec(
        lightPrimary = Color(0xFF475569),
        lightOnPrimary = Color.White,
        lightContainer = Color(0xFFE2E8F0),
        lightOnContainer = Color(0xFF1E293B),
        lightSecondary = Color(0xFF64748B),
        lightSecondaryContainer = Color(0xFFE7ECF2),
        lightOnSecondaryContainer = Color(0xFF27313F),
        lightTertiary = Color(0xFF5E6C84),
        lightTertiaryContainer = Color(0xFFE6EAF0),
        darkPrimary = Color(0xFFCBD5E1),
        darkOnPrimary = Color(0xFF0F172A),
        darkContainer = Color(0xFF2D3748),
        darkOnContainer = Color(0xFFE2E8F0),
        darkSecondary = Color(0xFF94A3B8),
        darkSecondaryContainer = Color(0xFF2B3544),
        darkOnSecondaryContainer = Color(0xFFE7ECF2),
        darkTertiary = Color(0xFFA8B4C7),
        darkTertiaryContainer = Color(0xFF323C4D)
    )
}

internal fun buildAppColorScheme(
    darkTheme: Boolean,
    accent: AppAccentColor
): ColorScheme {
    val spec = accentSpec(accent)
    return if (darkTheme) {
        darkColorScheme(
            primary = spec.darkPrimary,
            onPrimary = spec.darkOnPrimary,
            primaryContainer = spec.darkContainer,
            onPrimaryContainer = spec.darkOnContainer,
            secondary = spec.darkSecondary,
            secondaryContainer = spec.darkSecondaryContainer,
            onSecondaryContainer = spec.darkOnSecondaryContainer,
            tertiary = spec.darkTertiary,
            tertiaryContainer = spec.darkTertiaryContainer,
            background = NovelColors.GlassCanvasDark,
            onBackground = NovelColors.GlassOnDarkText,
            surface = NovelColors.GlassSurfaceDark,
            onSurface = NovelColors.GlassOnDarkText,
            surfaceVariant = Color(0xFF1C1C21),
            onSurfaceVariant = Color(0xFFA8A8B3),
            surfaceContainerLowest = Color(0xFF000000),
            surfaceContainerLow = Color(0xFF0A0A0C),
            surfaceContainer = Color(0xFF121215),
            surfaceContainerHigh = Color(0xFF1A1A1F),
            surfaceContainerHighest = Color(0xFF23232A),
            surfaceBright = Color(0xFF2C2C34),
            surfaceDim = Color(0xFF000000),
            outline = Color(0xFF42424A),
            outlineVariant = Color(0xFF23232A),
            error = Color(0xFFFF7B81)
        )
    } else {
        lightColorScheme(
            primary = spec.lightPrimary,
            onPrimary = spec.lightOnPrimary,
            primaryContainer = spec.lightContainer,
            onPrimaryContainer = spec.lightOnContainer,
            secondary = spec.lightSecondary,
            onSecondary = Color.White,
            secondaryContainer = spec.lightSecondaryContainer,
            onSecondaryContainer = spec.lightOnSecondaryContainer,
            tertiary = spec.lightTertiary,
            tertiaryContainer = spec.lightTertiaryContainer,
            background = Color(0xFFF2F2F7),
            onBackground = Color(0xFF1C1C22),
            surface = Color(0xFFFFFFFF),
            onSurface = Color(0xFF1C1C22),
            surfaceVariant = Color(0xFFE7E7EE),
            onSurfaceVariant = Color(0xFF5B5B66),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFF7F7FA),
            surfaceContainer = Color(0xFFF0F0F5),
            surfaceContainerHigh = Color(0xFFE9E9F0),
            surfaceContainerHighest = Color(0xFFE2E2EA),
            surfaceBright = Color(0xFFFFFFFF),
            surfaceDim = Color(0xFFDEDEE5),
            outline = Color(0xFFC9C9D1),
            outlineVariant = Color(0xFFE2E2E9),
            error = Color(0xFFE5484D)
        )
    }
}

@Composable
fun NovelAITheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    accentColor: AppAccentColor = AppAccentColor.INDIGO,
    content: @Composable () -> Unit
) {
    ProvideAdaptiveMetrics {
        MaterialTheme(
            colorScheme = buildAppColorScheme(darkTheme = darkTheme, accent = accentColor),
            typography = AppTypography,
            shapes = NovelShapes,
            content = content
        )
    }
}
