package com.example.myapplication.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val LightColors = lightColorScheme(
    primary = Pine,
    secondary = Clay,
    tertiary = PineDark,
    background = Sand,
    surface = Mist,
    onPrimary = Sand,
    onSecondary = Sand,
    onBackground = Ink,
    onSurface = Ink,
)

private val DarkColors = darkColorScheme(
    primary = Sand,
    secondary = Clay,
    tertiary = Mist,
    background = PineDark,
    surface = Pine,
    onPrimary = PineDark,
    onSecondary = Ink,
    onBackground = Sand,
    onSurface = Sand,
)

@Composable
fun VoiceTranscriberTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = LightColors,
        content = content,
    )
}
