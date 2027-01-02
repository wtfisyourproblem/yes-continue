package org.ao3reader

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import org.ao3reader.core.model.AppearanceSettings
import org.ao3reader.ui.theme.Ao3ReaderTheme

class MainActivity : ComponentActivity() {
    private val incomingUris = MutableStateFlow<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        if (savedInstanceState == null) {
            enqueueIncomingIntent(intent)
        }
        val container = (application as Ao3ReaderApplication).container
        setContent {
            val appearance by container.settings.appearance.collectAsStateWithLifecycle(
                initialValue = AppearanceSettings(),
            )
            Ao3ReaderTheme(background = appearance.background) {
                AppRoot(
                    container = container,
                    incomingUris = incomingUris,
                    onConsumeIncomingUris = { incomingUris.getAndUpdate { emptyList() } },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        enqueueIncomingIntent(intent)
    }

    private fun enqueueIncomingIntent(intent: Intent?) {
        val uris = extractIncomingFileUris(intent)
        if (uris.isNotEmpty()) {
            incomingUris.getAndUpdate { it + uris }
        }
    }

    private fun extractIncomingFileUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val raw = when (intent.action) {
            Intent.ACTION_VIEW -> buildList {
                intent.data?.let(::add)
                val clip = intent.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i)?.uri?.let(::add)
                    }
                }
            }
            Intent.ACTION_SEND -> listOfNotNull(readStreamExtra(intent))
            Intent.ACTION_SEND_MULTIPLE -> readStreamExtras(intent)
            else -> emptyList()
        }
        return raw.filter { uri ->
            val scheme = uri.scheme?.lowercase()
            scheme == "content" || scheme == "file"
        }.distinct()
    }

    private fun readStreamExtra(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

    private fun readStreamExtras(intent: Intent): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }
}
