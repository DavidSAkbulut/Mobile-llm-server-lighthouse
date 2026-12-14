package io.github.davidsakbulut.lighthouse

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.davidsakbulut.lighthouse.design.LighthouseColors
import io.github.davidsakbulut.lighthouse.design.LighthouseTheme
import io.github.davidsakbulut.lighthouse.feature.models.ModelsScreen
import io.github.davidsakbulut.lighthouse.feature.server.ServerScreen
import io.github.davidsakbulut.lighthouse.service.LlmServerService

class MainActivity : ComponentActivity() {

    // The server runs either way; the permission only makes its notification visible.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val pickModelFile =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) appContainer.models.importFrom(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The UI is always dark, so ask for light status/navigation bar icons regardless of system theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (savedInstanceState == null) LlmServerService.start(this)

        val container = appContainer
        setContent {
            val serverState by container.controller.state.collectAsStateWithLifecycle()
            val apiKey by container.apiKeys.key.collectAsStateWithLifecycle()
            val searchKey by container.searchKeys.key.collectAsStateWithLifecycle()
            val server = serverState.copy(apiKey = apiKey, searchKey = searchKey)
            val models by container.models.state.collectAsStateWithLifecycle()
            var tab by rememberSaveable { mutableIntStateOf(TAB_SERVER) }

            LighthouseTheme {
                Scaffold(
                    containerColor = LighthouseColors.Background,
                    bottomBar = {
                        NavigationBar(containerColor = LighthouseColors.Surface) {
                            val colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = LighthouseColors.Accent,
                                selectedTextColor = LighthouseColors.Accent,
                                indicatorColor = LighthouseColors.Accent.copy(alpha = 0.15f),
                                unselectedIconColor = LighthouseColors.Muted,
                                unselectedTextColor = LighthouseColors.Muted,
                            )
                            NavigationBarItem(
                                selected = tab == TAB_SERVER, onClick = { tab = TAB_SERVER },
                                icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                                label = { Text("Server") }, colors = colors,
                            )
                            NavigationBarItem(
                                selected = tab == TAB_MODELS, onClick = { tab = TAB_MODELS },
                                icon = { Icon(Icons.Filled.List, contentDescription = null) },
                                label = { Text("Models") }, colors = colors,
                            )
                        }
                    },
                ) { padding ->
                    when (tab) {
                        TAB_SERVER -> ServerScreen(
                            state = server,
                            onStart = { LlmServerService.start(this) },
                            onStop = { LlmServerService.stop(this) },
                            onOpen = ::openUrl,
                            onShare = ::shareUrl,
                            onManageModels = { tab = TAB_MODELS },
                            onApiKeyEnabled = container.apiKeys::setEnabled,
                            onNewApiKey = container.apiKeys::regenerate,
                            onSearchKey = container.searchKeys::set,
                            modifier = Modifier.padding(padding),
                        )
                        else -> ModelsScreen(
                            state = models,
                            actions = container.models,
                            // GGUF has no registered MIME type, so allow any file; the manager checks it.
                            onImportFile = { pickModelFile.launch(arrayOf("*/*")) },
                            modifier = Modifier.padding(padding),
                        )
                    }
                }
            }
        }
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
        }
    }

    private fun shareUrl(url: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
        startActivity(Intent.createChooser(send, null))
    }

    private companion object {
        const val TAB_SERVER = 0
        const val TAB_MODELS = 1
    }
}
