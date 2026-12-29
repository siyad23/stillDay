package dev.stillday.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Set by the desktop app to paint its window frame (the title bar) in the theme's colours. Receives the background and
 * the text colour; null leaves the frame alone.
 */
val LocalWindowFrameTint = staticCompositionLocalOf<((background: Color, content: Color) -> Unit)?> { null }

@Composable actual fun SystemBarsEffect(background: Color, content: Color) {
    val tint = LocalWindowFrameTint.current ?: return
    LaunchedEffect(tint, background, content) { tint(background, content) }
}
