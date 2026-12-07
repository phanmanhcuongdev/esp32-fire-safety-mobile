package vn.cuongdso.pccc.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFB5C9FF),
    onPrimary = Color(0xFF002B61),
    primaryContainer = Color(0xFF174479),
    onPrimaryContainer = Color(0xFFD8E3FF),
    secondaryContainer = Color(0xFF613E03),
    onSecondaryContainer = Color(0xFFFFDEAA),
    tertiary = Color(0xFF7BDCD0),
    tertiaryContainer = Color(0xFF144D33),
    onTertiaryContainer = Color(0xFFB6F2CE),
    background = Color(0xFF10141C),
    surface = Color(0xFF10141C)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF194A82),
    primaryContainer = Color(0xFFD8E8FF),
    onPrimaryContainer = Color(0xFF082D57),
    secondaryContainer = Color(0xFFFFE1B5),
    onSecondaryContainer = Color(0xFF543400),
    tertiary = Color(0xFF007B71),
    tertiaryContainer = Color(0xFFC4F0D6),
    onTertiaryContainer = Color(0xFF103D29),
    background = Color(0xFFF7F9FD),
    surface = Color(0xFFF7F9FD)
)

@Composable
fun PcccTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        typography = Typography,
        content = content
    )
}
