package com.v2ray.ang.ui.compose

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.MmkvManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// TIM3Ray brand colour: the amber of the logo. The accent of the dark scheme, and what glows in both.
private val Amber = Color(0xFFFFB938)

private val LightColor = lightColorScheme(
    primary = Color(0xFF7A5000), // Dark Amber, readable as text on white
    onPrimary = Color(0xFFFFFFFF), // White
    primaryContainer = Color(0xFFFFE2A8), // Pale Amber
    onPrimaryContainer = Color(0xFF271900), // Brown Black
    secondary = Color(0xFF7A5000), // Dark Amber
    onSecondary = Color(0xFFFFFFFF), // White
    secondaryContainer = Color(0xFFFFE9C2), // Pale Amber
    onSecondaryContainer = Color(0xFF271900), // Brown Black
    tertiary = Color(0xFF5B5341), // Warm Gray
    onTertiary = Color(0xFFFFFFFF), // White
    tertiaryContainer = Color(0xFFEAE1CD), // Light Warm Gray
    onTertiaryContainer = Color(0xFF1C1810), // Brown Black
    error = Color(0xFFBA1A1A), // Red
    errorContainer = Color(0xFFFFDAD6), // Light Red
    onError = Color(0xFFFFFFFF), // White
    onErrorContainer = Color(0xFF410002), // Dark Red
    background = Color(0xFFFFFFFF), // White
    onBackground = Color(0xFF1E1B16), // Near Black
    surface = Color(0xFFFFFFFF), // White
    onSurface = Color(0xFF1E1B16), // Near Black
    surfaceVariant = Color(0xFFEFE7D9), // Light Warm Gray
    onSurfaceVariant = Color(0xFF5A5347), // Warm Gray
    outline = Color(0xFF7D7567), // Medium Warm Gray
    outlineVariant = Color(0xFFDCD4C6), // Light Warm Gray
    inverseSurface = Color(0xFF34302A), // Dark Gray
    inverseOnSurface = Color(0xFFF8F0E5), // Very Light Gray
    inversePrimary = Amber,
    scrim = Color(0xFF000000), // Black
    surfaceTint = Color(0xFF7A5000), // Dark Amber
    surfaceContainerLowest = Color(0xFFFFFFFF), // White
    surfaceContainerLow = Color(0xFFFBF8F3), // Very Light Gray
    surfaceContainer = Color(0xFFF7F3EC), // Light Gray
    surfaceContainerHigh = Color(0xFFF2EDE4), // Light Gray
    surfaceContainerHighest = Color(0xFFECE6DB), // Light Gray
)

// TIM3Ray: the dark scheme uses true black (#000000) surfaces: black pixels are off on OLED screens.
private val DarkColor = darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF271900), // Brown Black
    primaryContainer = Color(0xFF4A3209), // Dark Amber
    onPrimaryContainer = Color(0xFFFFE2A8), // Pale Amber
    secondary = Amber,
    onSecondary = Color(0xFF271900), // Brown Black
    secondaryContainer = Color(0xFF3A2A0C), // Dark Amber
    onSecondaryContainer = Color(0xFFFFE2A8), // Pale Amber
    tertiary = Color(0xFFD8CBB2), // Light Warm Gray
    onTertiary = Color(0xFF2E2A20), // Dark Gray
    tertiaryContainer = Color(0xFF3A352A), // Warm Gray
    onTertiaryContainer = Color(0xFFF1E6D0), // Light Warm Gray
    error = Color(0xFFFFA595), // Light Red
    errorContainer = Color(0xFF7A1F12), // Dark Red
    onError = Color(0xFF5C0F05), // Deep Red
    onErrorContainer = Color(0xFFFFDAD3), // Light Red
    background = Color(0xFF000000), // True Black
    onBackground = Color(0xFFFAF6EF), // Warm White
    surface = Color(0xFF000000), // True Black
    onSurface = Color(0xFFFAF6EF), // Warm White
    surfaceVariant = Color(0xFF1C1914), // Near Black
    onSurfaceVariant = Color(0xFFB9B0A3), // Warm Gray
    outline = Color(0xFF857C6D), // Medium Warm Gray
    outlineVariant = Color(0xFF332E25), // Dark Warm Gray
    inverseSurface = Color(0xFFFAF6EF), // Warm White
    inverseOnSurface = Color(0xFF1E1B16), // Near Black
    inversePrimary = Color(0xFF7A5000), // Dark Amber
    scrim = Color(0xFF000000), // Black
    surfaceTint = Amber,
    surfaceContainerLowest = Color(0xFF000000), // True Black
    surfaceContainerLow = Color(0xFF0B0A08), // Near Black
    surfaceContainer = Color(0xFF100E0B), // Near Black
    surfaceContainerHigh = Color(0xFF16130F), // Near Black
    surfaceContainerHighest = Color(0xFF201C16), // Near Black
)

private val Outfit = FontFamily(
    Font(R.font.outfit_regular, FontWeight.Normal),
    Font(R.font.outfit_medium, FontWeight.Medium),
    Font(R.font.outfit_semibold, FontWeight.SemiBold),
)

private fun text(size: Int, line: Int, weight: FontWeight) = TextStyle(
    fontFamily = Outfit,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = 0.sp,
)

/** TIM3Ray: four sizes on every screen. 22 titles, 17 names, 15 text, 13 labels. */
private val AppTypography = run {
    val title = text(22, 28, FontWeight.SemiBold)
    val name = text(17, 23, FontWeight.Medium)
    val body = text(15, 22, FontWeight.Normal)
    val label = text(13, 18, FontWeight.Normal)
    Typography(
        displayLarge = title, displayMedium = title, displaySmall = title,
        headlineLarge = title, headlineMedium = title, headlineSmall = title,
        titleLarge = title,
        titleMedium = name.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = body.copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = name,
        bodyMedium = body,
        bodySmall = label,
        labelLarge = body.copy(fontWeight = FontWeight.Medium),
        labelMedium = label.copy(fontWeight = FontWeight.Medium),
        labelSmall = label.copy(fontWeight = FontWeight.Medium),
    )
}

// Toast Colors 85%
val toastNormalBgLight = Color(0xD9353A3E) // Dark Gray
val toastNormalBgDark = Color(0xD94A4F54) // Darker Gray
val toastSuccessBg = Color(0xD9388E3C) // Green
val toastErrorBg = Color(0xD9D50000) // Red
val toastInfoBg = Color(0xD93F51B5) // Indigo Blue
val toastIconCircleBg = Color(0x33FFFFFF) // Semi-transparent White
val toastTextColor = Color.White // White

object ThemeManager {
    private val _themeMode = MutableStateFlow(
        MmkvManager.decodeSettingsString(AppConfig.PREF_UI_MODE_NIGHT, "2") ?: "2"
    )
    val themeMode: StateFlow<String> = _themeMode.asStateFlow()

    private val _dynamicColorEnabled = MutableStateFlow(
        MmkvManager.decodeSettingsBool(AppConfig.PREF_DYNAMIC_COLOR, false)
    )
    val dynamicColorEnabled: StateFlow<Boolean> = _dynamicColorEnabled.asStateFlow()

    fun setThemeMode(mode: String) {
        MmkvManager.encodeSettings(AppConfig.PREF_UI_MODE_NIGHT, mode)
        _themeMode.value = mode
    }

    fun setDynamicColorEnabled(enabled: Boolean) {
        MmkvManager.encodeSettings(AppConfig.PREF_DYNAMIC_COLOR, enabled)
        _dynamicColorEnabled.value = enabled
    }

    fun refresh() {
        _themeMode.value =
            MmkvManager.decodeSettingsString(AppConfig.PREF_UI_MODE_NIGHT, "2") ?: "2"
        _dynamicColorEnabled.value =
            MmkvManager.decodeSettingsBool(AppConfig.PREF_DYNAMIC_COLOR, false)
    }
}

@Composable
fun resolveDarkTheme(): Boolean {
    val mode by ThemeManager.themeMode.collectAsState()
    return when (mode) {
        "1" -> false
        "2" -> true
        else -> isSystemInDarkTheme()
    }
}

val LocalDarkTheme = compositionLocalOf { false }

@Composable
fun AppTheme(
    darkTheme: Boolean = resolveDarkTheme(),
    content: @Composable () -> Unit
) {
    val dynamicColor by ThemeManager.dynamicColorEnabled.collectAsState()
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> DarkColor
        else -> LightColor
    }
    val snackbarController = rememberAppSnackbarController()

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context as? Activity ?: return@SideEffect
            val window = activity.window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(
        LocalDarkTheme provides darkTheme,
        LocalAppSnackbar provides snackbarController
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                AppSnackbarBridge(controller = snackbarController)
                content()
                AppSnackbarHost(hostState = snackbarController.hostState)
            }
        }
    }
}
