package com.becoming.dashboard.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val cream = Color(0xFFF7F4EC)
private val ink = Color(0xFF20231F)
private val sage = Color(0xFF315A47)
private val linen = Color(0xFFFFFDF8)
private val mist = Color(0xFFE3EBDF)
private val coal = Color(0xFF191D1A)
private val pine = Color(0xFF293A31)
private val mint = Color(0xFFB2D6BC)
private val light = lightColorScheme(
    primary = sage, onPrimary = Color.White, primaryContainer = mist, onPrimaryContainer = ink,
    background = cream, onBackground = ink, surface = linen, onSurface = ink,
    surfaceVariant = Color(0xFFEDECE3), onSurfaceVariant = Color(0xFF555E54),
    secondary = sage, onSecondary = Color.White, secondaryContainer = mist, onSecondaryContainer = sage,
    outline = Color(0xFF70796F), outlineVariant = Color(0xFFDCDDD2),
    inverseSurface = ink, inverseOnSurface = cream, inversePrimary = mint, surfaceTint = sage
)
private val dark = darkColorScheme(
    primary = mint, onPrimary = coal, primaryContainer = pine, onPrimaryContainer = cream,
    background = coal, onBackground = cream, surface = Color(0xFF242924), onSurface = cream,
    surfaceVariant = Color(0xFF343A33), onSurfaceVariant = Color(0xFFCACDC1),
    secondary = mint, onSecondary = ink, secondaryContainer = pine, onSecondaryContainer = mint,
    outline = Color(0xFF929C90), outlineVariant = Color(0xFF424A41),
    inverseSurface = cream, inverseOnSurface = ink, inversePrimary = sage, surfaceTint = mint
)
private val type = Typography().let {
    it.copy(
        headlineLarge = it.headlineLarge.copy(fontFamily = FontFamily.Serif, fontSize = 34.sp, lineHeight = 42.sp),
        headlineMedium = it.headlineMedium.copy(fontFamily = FontFamily.Serif, lineHeight = 36.sp),
        titleLarge = it.titleLarge.copy(fontFamily = FontFamily.Serif, fontSize = 23.sp, lineHeight = 30.sp),
        labelLarge = it.labelLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 21.sp)
    )
}

@Composable
fun PlannerTheme(darkBedtimeTheme: Boolean = false, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (darkBedtimeTheme || isSystemInDarkTheme()) dark else light,
        typography = type, content = content)
}
