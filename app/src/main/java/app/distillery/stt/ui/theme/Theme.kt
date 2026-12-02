// SPDX-License-Identifier: Apache-2.0
package app.distillery.stt.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * Material 3 Expressive with the system's dynamic (wallpaper) colors.
 * Android 16+ always provides dynamic colors, so there's no static fallback.
 * Colour roles match the system Settings app, so cards stand out the same way: pages use
 * surfaceContainer (as does the bottom bar, which blends into them) and cards surfaceBright.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DistilleryTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val wallpaper = if (isSystemInDarkTheme()) {
        dynamicDarkColorScheme(context)
    } else {
        dynamicLightColorScheme(context)
    }
    val colorScheme = wallpaper.copy(
        background = wallpaper.surfaceContainer,
        surface = wallpaper.surfaceContainer,
    )
    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}
