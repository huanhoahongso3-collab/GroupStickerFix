@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dhp.tpl.groupstickerfix

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

@Composable
fun GsfExpressiveTheme(
    themeMode: String,
    content: @Composable () -> Unit,
) {
    val ctx = LocalContext.current
    val dark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val scheme = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else if (dark) {
        darkColorScheme(
            primary = Color(0xFFFFB0CD),
            onPrimary = Color(0xFF5D1137),
            primaryContainer = Color(0xFF7B294E),
            onPrimaryContainer = Color(0xFFFFD8E6),
            secondary = Color(0xFFE2BDC9),
            secondaryContainer = Color(0xFF5A3F49),
            onSecondaryContainer = Color(0xFFFFD8E6),
            surface = Color(0xFF181114),
            surfaceContainerLow = Color(0xFF21191D),
            surfaceContainer = Color(0xFF251D21),
            surfaceContainerHigh = Color(0xFF30272B),
            surfaceContainerHighest = Color(0xFF3B3236),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF984065),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFFFD8E6),
            onPrimaryContainer = Color(0xFF3E0020),
            secondary = Color(0xFF735761),
            secondaryContainer = Color(0xFFFED9E5),
            onSecondaryContainer = Color(0xFF2A151D),
            surface = Color(0xFFFFF8F9),
            surfaceContainerLow = Color(0xFFFFF0F3),
            surfaceContainer = Color(0xFFFAEAEE),
            surfaceContainerHigh = Color(0xFFF4E4E8),
            surfaceContainerHighest = Color(0xFFEEDEE3),
        )
    }
    val activity = ctx as? ComponentActivity
    SideEffect {
        activity?.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ) { dark },
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ) { dark },
        )
    }
    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}
