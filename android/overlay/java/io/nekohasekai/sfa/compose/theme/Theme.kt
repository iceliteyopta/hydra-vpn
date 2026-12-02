package io.nekohasekai.sfa.compose.theme

import android.app.Activity
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

val HydraBg = Color(0xff090c14)
val HydraSidebar = Color(0xff0d111c)
val HydraPanel = Color(0xff121725)
val HydraRaised = Color(0xff191f31)
val HydraBorder = Color(0xff283048)
val HydraText = Color(0xffe6ecff)
val HydraMuted = Color(0xff808caf)
val HydraCyan = Color(0xff22d3ee)
val HydraViolet = Color(0xffa855f7)
val HydraGood = Color(0xff34d399)
val HydraWarn = Color(0xfffbbf24)
val HydraBad = Color(0xfff87171)

private val scheme = darkColorScheme(
    primary = HydraCyan, onPrimary = HydraBg, primaryContainer = HydraCyan.copy(alpha = .15f).compositeOver(HydraPanel), onPrimaryContainer = HydraCyan,
    secondary = HydraViolet, onSecondary = HydraBg, secondaryContainer = HydraViolet.copy(alpha = .17f).compositeOver(HydraSidebar), onSecondaryContainer = HydraText,
    tertiary = HydraGood, onTertiary = HydraBg, background = HydraBg, onBackground = HydraText,
    surface = HydraBg, onSurface = HydraText, surfaceVariant = HydraRaised, onSurfaceVariant = HydraMuted,
    surfaceContainerLowest = HydraBg, surfaceContainerLow = HydraSidebar, surfaceContainer = HydraPanel,
    surfaceContainerHigh = HydraRaised, surfaceContainerHighest = HydraRaised,
    surfaceTint = HydraCyan, outline = HydraMuted, outlineVariant = HydraBorder, error = HydraBad, onError = HydraBg,
)

@Composable
fun Theme(content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        (view.context as? Activity)?.window?.let {
            WindowCompat.getInsetsController(it, view).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }
    MaterialTheme(colorScheme = scheme, typography = Typography, shapes = Shapes, content = content)
}
