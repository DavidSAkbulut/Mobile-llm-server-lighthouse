package com.januam.localllm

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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.januam.localllm.design.LighthouseTheme
import com.januam.localllm.feature.server.ServerScreen
import com.januam.localllm.service.LlmServerService

class MainActivity : ComponentActivity() {

    // The server runs either way; the permission only makes its notification visible.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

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

        val controller = appContainer.controller
        setContent {
            val state by controller.state.collectAsStateWithLifecycle()
            LighthouseTheme {
                ServerScreen(
                    state = state,
                    onStart = { LlmServerService.start(this) },
                    onStop = { LlmServerService.stop(this) },
                    onOpen = { url ->
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        } catch (_: ActivityNotFoundException) {
                        }
                    },
                    onShare = { url ->
                        val send = Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, url)
                        startActivity(Intent.createChooser(send, null))
                    },
                )
            }
        }
    }
}

private operator fun <T> androidx.compose.runtime.State<T>.getValue(thisObj: Any?, property: kotlin.reflect.KProperty<*>): T = value
