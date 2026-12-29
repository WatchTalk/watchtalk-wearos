package com.watchtalk.wear

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import androidx.core.content.ContextCompat
import com.watchtalk.wear.audio.AndroidCallAudioEngine
import com.watchtalk.wear.audio.WavPlayer
import com.watchtalk.wear.call.CallForegroundService
import com.watchtalk.wear.complication.ComplicationSnapshotStore
import com.watchtalk.wear.haptics.AndroidWristHaptics
import com.watchtalk.wear.haptics.WristHaptics
import com.watchtalk.wear.network.ComplicationsSnapshot
import com.watchtalk.wear.network.OkHttpAgentSocket
import com.watchtalk.wear.network.OkHttpWatchTalkApi
import com.watchtalk.wear.protocol.ClientInfo
import com.watchtalk.wear.session.AcknowledgmentStore
import com.watchtalk.wear.session.ServerStatusController
import com.watchtalk.wear.session.SessionController
import com.watchtalk.wear.session.VoicemailController
import com.watchtalk.wear.settings.BuildPrefillValues
import com.watchtalk.wear.settings.KeystoreSecretStore
import com.watchtalk.wear.settings.ServerConfigResult
import com.watchtalk.wear.settings.ServerSettings
import com.watchtalk.wear.settings.SharedPreferencesStore
import com.watchtalk.wear.settings.VoiceSettings
import com.watchtalk.wear.tile.WatchTalkTileService
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Dedicated single-threaded high-priority dispatcher for SessionController so
    // WebSocket control/audio framing stays strictly FIFO-ordered while pure-Java
    // Concentus Opus decoding never blocks the UI Main Thread.
    private val sessionDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            runnable.run()
        }, "WatchTalk-Session").apply {
            isDaemon = true
        }
    }.asCoroutineDispatcher()
    val sessionScope = CoroutineScope(SupervisorJob() + sessionDispatcher)

    val prefs = SharedPreferencesStore(appContext)
    val secrets = KeystoreSecretStore(appContext)
    val settings = ServerSettings(prefs, secrets).apply {
        importBuildValuesIfNeeded(
            BuildPrefillValues(
                serverUrl = BuildConfig.PREFILL_SERVER_URL,
                serverToken = BuildConfig.PREFILL_SERVER_TOKEN,
                tunnelUrl = BuildConfig.PREFILL_TUNNEL_URL,
                accessClientId = BuildConfig.PREFILL_ACCESS_CLIENT_ID,
                accessClientSecret = BuildConfig.PREFILL_ACCESS_CLIENT_SECRET,
            )
        )
    }

    val voices = VoiceSettings(prefs)
    val api = OkHttpWatchTalkApi()
    val acknowledgments = AcknowledgmentStore(File(appContext.cacheDir, "acknowledgments"))
    val previewPlayer = WavPlayer()
    val complicationStore = ComplicationSnapshotStore(prefs)
    val haptics: WristHaptics = AndroidWristHaptics(appContext)

    /** Persists a fresh snapshot and nudges bound watch faces + Glance Tile to re-render. */
    private val onComplicationsUpdated: (ComplicationsSnapshot) -> Unit = { snapshot ->
        appScope.launch(Dispatchers.Default) {
            complicationStore.save(snapshot)
            ComplicationSnapshotStore.requestWatchFaceUpdate(appContext)
            WatchTalkTileService.requestTileUpdate(appContext)
        }
    }

    /** Best-effort complications refresh, e.g. when a call returns to Idle or after pairing. */
    fun refreshComplications() {
        val config = (settings.configuration() as? ServerConfigResult.Success)?.config ?: return
        appScope.launch {
            runCatching { api.complications(config) }
                .getOrNull()
                ?.let(onComplicationsUpdated)
        }
    }

    /** Atomically removes pairing credentials, cached tenant data, and triggers watch-face + Tile redraw. */
    fun unpairWatch() {
        settings.unpair()
        complicationStore.clear()
        acknowledgments.clear()
        ComplicationSnapshotStore.requestWatchFaceUpdate(appContext)
        WatchTalkTileService.requestTileUpdate(appContext)
    }

    /** Refreshes server status, watch face, and Tile immediately after pairing succeeds. */
    fun onPaired() {
        complicationStore.refreshFromPrefs()
        ComplicationSnapshotStore.requestWatchFaceUpdate(appContext)
        WatchTalkTileService.requestTileUpdate(appContext)
        appScope.launch { serverStatus.checkOnce() }
    }

    val clientInfo = ClientInfo(
        app = "WatchTalk",
        appVersion = BuildConfig.VERSION_NAME,
        platform = "wearOS",
        osVersion = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString(),
        deviceModel = listOfNotNull(Build.MANUFACTURER, Build.MODEL)
            .joinToString(" ")
            .trim()
            .ifEmpty { "Wear OS Watch" },
    )

    val voicemails = VoicemailController(
        scope = appScope,
        api = api,
        configurationProvider = { settings.configuration() },
    )

    val session: SessionController = SessionController(
        scope = sessionScope,
        socket = OkHttpAgentSocket(appContext),
        audio = AndroidCallAudioEngine(appContext),
        api = api,
        clientInfo = clientInfo,
        voices = voices,
        acknowledgments = acknowledgments,
        configurationProvider = { settings.configuration() },
        hasMicPermission = {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        },
        onCallServiceState = { phase, isMuted, staged ->
            appScope.launch(Dispatchers.Default) {
                CallForegroundService.syncWithPhase(appContext, phase, isMuted, staged)
            }
            if (phase == SessionController.Phase.Idle) {
                appScope.launch {
                    voicemails.refresh()
                    refreshComplications()
                }
            }
        },
        onComplicationsUpdated = onComplicationsUpdated,
        haptics = haptics,
        audioStartContext = Dispatchers.IO,
    )

    val serverStatus = ServerStatusController(
        scope = appScope,
        api = api,
        voices = voices,
        acknowledgments = acknowledgments,
        configurationProvider = { settings.configuration() },
        onServerLive = {
            session.clearTransientServerFailure()
            voicemails.refresh()
        },
        onComplicationsUpdated = onComplicationsUpdated,
    )
}

class WatchTalkApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
