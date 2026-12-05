package com.projectmediapro.app


import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.projectmediapro.app.navigation.AppNavHost
import com.projectmediapro.app.settings.ThemePreference
import com.projectmediapro.core.designsystem.theme.MediaProTheme


/**
 * Single-activity edge-to-edge host (API 36 safe). Theme resolution follows the
 * DataStore-backed preference; transient media caches are released through the
 * container's trim registry rather than direct editor coupling.
 */
class MainActivity : ComponentActivity() {


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as MediaProApplication).container
        setContent {
            val themePreference by container.themePreferencesStore.themePreference
                .collectAsStateWithLifecycle(initialValue = ThemePreference.SYSTEM)
            val useDarkTheme = when (themePreference) {
                ThemePreference.SYSTEM -> isSystemInDarkTheme()
                ThemePreference.LIGHT -> false
                ThemePreference.DARK -> true
            }
            DisposableEffect(useDarkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        Color.TRANSPARENT,
                        Color.TRANSPARENT,
                    ) { useDarkTheme },
                    navigationBarStyle = SystemBarStyle.auto(
                        Color.TRANSPARENT,
                        Color.TRANSPARENT,
                    ) { useDarkTheme },
                )
                onDispose {}
            }
            MediaProTheme(darkTheme = useDarkTheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    AppNavHost(container = container)
                }
            }
        }
    }


    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        (application as MediaProApplication).container.onTrimMemory(level)
    }
}
