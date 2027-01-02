package org.ao3reader.shared

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.ao3reader.AppContainer
import org.ao3reader.AppRoot
import org.ao3reader.core.model.AppearanceSettings
import org.ao3reader.platform.LocalPlatformContext
import org.ao3reader.ui.theme.Ao3ReaderTheme

@Composable
fun Ao3SharedApp(container: AppContainer) {
    val appearance by container.settings.appearance.collectAsStateWithLifecycle(
        initialValue = AppearanceSettings(),
    )
    CompositionLocalProvider(
        LocalPlatformContext provides container.platformContext,
    ) {
        Ao3ReaderTheme(background = appearance.background) {
            Surface(modifier = Modifier.fillMaxSize()) {
                AppRoot(container = container)
            }
        }
    }
}
