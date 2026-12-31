package com.watchtalk.wear

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.watchtalk.wear.session.SessionController
import com.watchtalk.wear.ui.ROUTE_PAIR_WATCH
import com.watchtalk.wear.ui.WatchTalkWearApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val pendingRoute = MutableStateFlow<String?>(null)
    private val pendingStartCall = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val appContainer = (application as WatchTalkApplication).container

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                appContainer.session.phase.collect { phase ->
                    val keepAwake = phase != SessionController.Phase.Idle &&
                        phase !is SessionController.Phase.Failed
                    if (keepAwake) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
            }
        }

        setContent {
            WatchTalkWearApp(
                container = appContainer,
                pendingRoute = pendingRoute,
                pendingStartCall = pendingStartCall,
            )
        }
        handleLaunchIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        val data = intent?.data
        if (data != null && data.scheme == "watchtalk" && data.host == "pair") {
            val host = data.getQueryParameter("host")?.trim().orEmpty()
            val rawCode = data.getQueryParameter("code")
                ?: data.fragment?.takeIf { it.startsWith("code=") }?.removePrefix("code=")
            val appContainer = (application as WatchTalkApplication).container
            if (host.isNotEmpty()) {
                appContainer.settings.setGatewayHost(host)
            }
            if (!rawCode.isNullOrBlank()) {
                appContainer.settings.setPendingPairingCode(rawCode)
            }
            pendingRoute.value = ROUTE_PAIR_WATCH
            return
        }
        val action = intent?.getStringExtra(EXTRA_TILE_ACTION) ?: intent?.action ?: return
        when (action) {
            ACTION_OPEN_PAIRING -> pendingRoute.value = ROUTE_PAIR_WATCH
            // Externally triggerable intents (tile extra, Assist, voice
            // command) only open the app: any foreground app can forge
            // them, so the mic starts only on an in-app tap.
            ACTION_START_CALL,
            Intent.ACTION_ASSIST,
            "android.intent.action.VOICE_COMMAND",
            -> Unit
        }
    }

    companion object {
        const val ACTION_START_CALL = "com.watchtalk.wear.action.START_CALL"
        const val ACTION_OPEN_PAIRING = "com.watchtalk.wear.action.OPEN_PAIRING"
        const val EXTRA_TILE_ACTION = "watchtalk_tile_action"
    }
}
