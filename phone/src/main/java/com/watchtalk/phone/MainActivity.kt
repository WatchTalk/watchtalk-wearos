package com.watchtalk.phone

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.watchtalk.phone.protocol.EluvixDeepLink
import com.watchtalk.phone.protocol.PhoneWireProtocol
import com.watchtalk.phone.ui.EluvixPhoneApp
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val deepLinks = MutableStateFlow<EluvixDeepLink?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as EluvixPhoneApplication).container
        setContent {
            EluvixPhoneApp(container = container, pendingDeepLink = deepLinks)
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val raw = intent?.data?.toString() ?: return
        deepLinks.value = PhoneWireProtocol.parseDeepLink(raw)
    }
}
