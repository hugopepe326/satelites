package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

private val OrbitalColorScheme = darkColorScheme(
    primary = AgencyUsaCyan,
    onPrimary = SpaceDeep,
    secondary = SkyAccent,
    onSecondary = SpaceDeep,
    tertiary = AgencyEsaViolet,
    onTertiary = TextPrimary,
    background = SpaceDeep,
    onBackground = TextPrimary,
    surface = SpaceSurface,
    onSurface = TextPrimary,
    surfaceVariant = SpaceSurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = HudBorderGlow,
    error = AlertRed,
    onError = TextPrimary,
)

private val OrbitalShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
)

@Composable
fun OrbitalTrackerTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = OrbitalColorScheme,
        typography = OrbitalTypography,
        shapes = OrbitalShapes,
        content = content,
    )
}
