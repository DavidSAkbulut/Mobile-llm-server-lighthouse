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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import io.github.davidsakbulut.lighthouse.chat.ChatScreen
import io.github.davidsakbulut.lighthouse.chat.ChatStorage
import io.github.davidsakbulut.lighthouse.chat.ChatWebView
import io.github.davidsakbulut.lighthouse.design.LighthouseColors
import io.github.davidsakbulut.lighthouse.design.LighthouseTheme
import io.github.davidsakbulut.lighthouse.feature.models.ModelsScreen
import io.github.davidsakbulut.lighthouse.feature.server.MeshActions
import io.github.davidsakbulut.lighthouse.feature.server.MeshPeerUi
import io.github.davidsakbulut.lighthouse.feature.server.MeshUiState
import io.github.davidsakbulut.lighthouse.feature.server.ServerScreen
import io.github.davidsakbulut.lighthouse.feature.server.ServerUiState
import io.github.davidsakbulut.lighthouse.service.LlmServerService

class MainActivity : ComponentActivity() {

    // The server runs either way; the permission only makes its notification visible.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val pickModelFile =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) appContainer.models.importFrom(uri)
        }

    /** The chat page's open file picker; answered once, then cleared. */
    private var pendingFiles: ValueCallback<Array<Uri>>? = null

    private val pickChatFiles =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            pendingFiles?.onReceiveValue(pickedUris(result.resultCode, result.data))
            pendingFiles = null
        }

    /** The picked files: several come back as ClipData, which parseResult ignores. */
    private fun pickedUris(resultCode: Int, data: Intent?): Array<Uri>? {
        if (resultCode != RESULT_OK || data == null) return null
        val clip = data.clipData
        if (clip != null && clip.itemCount > 0) return Array(clip.itemCount) { clip.getItemAt(it).uri }
        return WebChromeClient.FileChooserParams.parseResult(resultCode, data)
    }

    private val chatHolder = lazy {
        ChatWebView(
            context = this,
            background = LighthouseColors.Background.toArgb(),
            apiKey = appContainer.apiKeys::current,
            storage = ChatStorage(java.io.File(filesDir, "chat")),
            pickFiles = ::openFilePicker,
        )
    }

    @OptIn(ExperimentalLayoutApi::class)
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
            val webSearch by container.webSearch.enabled.collectAsStateWithLifecycle()
            val meshState by container.mesh.state.collectAsStateWithLifecycle()
            // The peers change on their own; read them every few seconds while the app is open.
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            val meshPeers by produceState(emptyList<MeshPeerUi>(), meshState, serverState.status) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (true) {
                        value = container.server.meshInfo()?.peers.orEmpty().map {
                            MeshPeerUi(it.name, it.url, it.models, it.load, it.layers, it.freeMb)
                        }
                        delay(2_000)
                    }
                }
            }
            val server = serverState.copy(
                apiKey = apiKey,
                webSearch = webSearch,
                mesh = MeshUiState(
                    meshState.enabled, meshState.key, android.os.Build.MODEL.orEmpty(), meshPeers,
                    lend = meshState.lend, split = meshState.split,
                ),
            )
            val models by container.models.state.collectAsStateWithLifecycle()
            var tab by rememberSaveable { mutableIntStateOf(TAB_CHAT) }
            // Back steps through the chat, and from the other tabs returns to the chat.
            BackHandler(enabled = tab != TAB_CHAT) { tab = TAB_CHAT }
            BackHandler(enabled = tab == TAB_CHAT) { if (!chat.goBack()) moveTaskToBack(true) }

            // Like a messenger: while typing in the chat the tab bar steps aside and the message box
            // sits right on top of the keyboard.
            val typing = tab == TAB_CHAT && WindowInsets.isImeVisible

            LighthouseTheme {
                Scaffold(
                    containerColor = LighthouseColors.Background,
                    bottomBar = {
                        if (!typing) NavigationBar(containerColor = LighthouseColors.Surface) {
                            val colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = LighthouseColors.Accent,
                                selectedTextColor = LighthouseColors.Accent,
                                indicatorColor = LighthouseColors.Accent.copy(alpha = 0.15f),
                                unselectedIconColor = LighthouseColors.Muted,
                                unselectedTextColor = LighthouseColors.Muted,
                            )
                            NavigationBarItem(
                                selected = tab == TAB_CHAT, onClick = { tab = TAB_CHAT },
                                icon = { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null) },
                                label = { Text("Chat") }, colors = colors,
                            )
                            NavigationBarItem(
                                selected = tab == TAB_MODELS, onClick = { tab = TAB_MODELS },
                                icon = { Icon(Icons.Filled.List, contentDescription = null) },
                                label = { Text("Models") }, colors = colors,
                            )
                            NavigationBarItem(
                                selected = tab == TAB_SERVER, onClick = { tab = TAB_SERVER },
                                icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                                label = { Text("Server") }, colors = colors,
                            )
                        }
                    },
                ) { padding ->
                    when (tab) {
                        TAB_CHAT -> ChatScreen(
                            server = server,
                            chat = chat,
                            onStart = { LlmServerService.start(this) },
                            onOpenServer = { tab = TAB_SERVER },
                            modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding(),
                        )
                        TAB_SERVER -> ServerScreen(
                            state = server,
                            onStart = { LlmServerService.start(this) },
                            onStop = { LlmServerService.stop(this) },
                            onOpen = ::openUrl,
                            onShare = ::shareUrl,
                            onManageModels = { tab = TAB_MODELS },
                            onApiKeyEnabled = container.apiKeys::setEnabled,
                            onNewApiKey = container.apiKeys::regenerate,
                            onWebSearchEnabled = container.webSearch::set,
                            onPort = { port ->
                                if (container.ports.set(port)) {
                                    if (server.status == ServerUiState.Status.Stopped) {
                                        container.controller.update { it.copy(port = port, error = null) }
                                    } else {
                                        LlmServerService.restart(this)
                                    }
                                }
                            },
                            modifier = Modifier.padding(padding),
                            meshActions = MeshActions(
                                onEnabled = { on -> container.mesh.setEnabled(on); applyMesh(server.status) },
                                onJoin = { key -> container.mesh.join(key).also { if (it) applyMesh(server.status) } },
                                onNewKey = { container.mesh.renew(); applyMesh(server.status) },
                                onLend = { on -> container.mesh.setLend(on); applyMesh(server.status) },
                                // Read at the next model load; the server need not restart.
                                onSplit = { on -> container.mesh.setSplit(on) },
                            ),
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

    /** A mesh change takes effect when the server starts again. */
    private fun applyMesh(status: ServerUiState.Status) {
        if (status != ServerUiState.Status.Stopped) LlmServerService.restart(this)
    }

    /** Opens the system file picker for the chat's attach button. */
    private fun openFilePicker(params: WebChromeClient.FileChooserParams, callback: ValueCallback<Array<Uri>>): Boolean {
        pendingFiles?.onReceiveValue(null) // a picker left open earlier must be answered
        pendingFiles = callback
        return try {
            val intent = params.createIntent()
        if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        pickChatFiles.launch(intent)
            true
        } catch (_: ActivityNotFoundException) {
            pendingFiles = null
            false
        }
    }

    private val chat by chatHolder

    override fun onDestroy() {
        if (isFinishing && chatHolder.isInitialized()) chat.destroy()
        super.onDestroy()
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
        const val TAB_CHAT = 0
        const val TAB_MODELS = 1
        const val TAB_SERVER = 2
    }
}
