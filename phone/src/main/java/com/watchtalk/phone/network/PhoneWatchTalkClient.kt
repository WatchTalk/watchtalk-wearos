package com.watchtalk.phone.network

import android.content.Context
import android.os.Build
import android.os.Process
import com.watchtalk.phone.audio.PhoneAudioEngine
import com.watchtalk.phone.audio.PhoneCallForegroundService
import com.watchtalk.phone.protocol.ComplicationsSnapshot
import com.watchtalk.phone.protocol.PairingRedeemResponse
import com.watchtalk.phone.protocol.PhoneClientMessages
import com.watchtalk.phone.protocol.PhoneServerMessage
import com.watchtalk.phone.protocol.PhoneWireProtocol
import com.watchtalk.phone.protocol.VoiceCatalog
import com.watchtalk.phone.protocol.VoiceOption
import com.watchtalk.phone.protocol.VoicemailItem
import com.watchtalk.phone.settings.PhoneSettings
import com.watchtalk.wear.audio.PhoneOpusDecoder
import com.watchtalk.wear.audio.PhoneOpusEncoder
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

data class TranscriptLine(
    val role: String,
    val text: String,
)

class PhoneWatchTalkRestClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun redeemPairing(
        gatewayHostOrUrl: String,
        code: String,
        deviceModel: String = Build.MODEL ?: "Android Phone",
    ): PairingRedeemResponse = withContext(Dispatchers.IO) {
        val base = PhoneWireProtocol.buildHttpBase(gatewayHostOrUrl)
        val payload = buildJsonObject {
            put("code", PhoneWireProtocol.normalizePairingCode(code))
            put("platform", "android")
            put("device_model", deviceModel)
        }.toString()
        val req = Request.Builder()
            .url("$base/pair")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        http.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw IOException("Pairing failed (HTTP ${res.code})")
            }
            val obj = json.parseToJsonElement(raw).jsonObject
            PairingRedeemResponse(
                userId = obj["user_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                displayName = obj["display_name"]?.jsonPrimitive?.contentOrNull,
                deviceId = obj["device_id"]?.jsonPrimitive?.contentOrNull,
                token = obj["token"]?.jsonPrimitive?.contentOrNull ?: throw IOException("Missing token in pairing response"),
                tailnetUrl = obj["tailnet_url"]?.jsonPrimitive?.contentOrNull,
                tunnelUrl = obj["tunnel_url"]?.jsonPrimitive?.contentOrNull,
            )
        }
    }

    suspend fun fetchVoices(gatewayHostOrUrl: String, token: String): VoiceCatalog? = withContext(Dispatchers.IO) {
        val base = PhoneWireProtocol.buildHttpBase(gatewayHostOrUrl)
        val req = Request.Builder()
            .url("$base/voices")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        runCatching {
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val obj = json.parseToJsonElement(res.body?.string().orEmpty()).jsonObject
                val arr = obj["voices"] as? JsonArray ?: return@use null
                val opts = arr.mapNotNull { el ->
                    val v = el as? JsonObject ?: return@mapNotNull null
                    val id = v["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    VoiceOption(id = id, name = v["name"]?.jsonPrimitive?.contentOrNull ?: id)
                }
                val current = obj["voice"]?.jsonPrimitive?.contentOrNull ?: opts.firstOrNull()?.id ?: return@use null
                VoiceCatalog(opts, current)
            }
        }.getOrNull()
    }

    suspend fun fetchAcknowledgmentWav(gatewayHostOrUrl: String, token: String, voiceId: String): ByteArray? =
        withContext(Dispatchers.IO) {
            val base = PhoneWireProtocol.buildHttpBase(gatewayHostOrUrl)
            val encodedVoiceId = URLEncoder.encode(voiceId, "UTF-8")
            val req = Request.Builder()
                .url("$base/voices/$encodedVoiceId/acknowledgment")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            runCatching {
                http.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use null
                    res.body?.bytes()?.takeIf { it.size > 44 }
                }
            }.getOrNull()
        }

    suspend fun fetchVoicemails(gatewayHostOrUrl: String, token: String): List<VoicemailItem> =
        withContext(Dispatchers.IO) {
            val base = PhoneWireProtocol.buildHttpBase(gatewayHostOrUrl)
            val req = Request.Builder()
                .url("$base/voicemails")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            runCatching {
                http.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use emptyList()
                    val root = json.parseToJsonElement(res.body?.string().orEmpty())
                    val arr = (root as? JsonObject)?.get("voicemails")?.jsonArray ?: (root as? JsonArray) ?: return@use emptyList()
                    arr.mapNotNull { el ->
                        val v = el as? JsonObject ?: return@mapNotNull null
                        val id = v["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        VoicemailItem(
                            id = id,
                            title = v["title"]?.jsonPrimitive?.contentOrNull ?: v["summary"]?.jsonPrimitive?.contentOrNull ?: "Voicemail",
                            createdAt = v["created_at"]?.jsonPrimitive?.contentOrNull,
                            durationSeconds = v["duration_s"]?.jsonPrimitive?.doubleOrNull,
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
}

class PhoneCallController(
    private val context: Context,
    private val settings: PhoneSettings,
    private val brainApi: EluvixBrainApi,
    private val restClient: PhoneWatchTalkRestClient,
    private val onComplications: (ComplicationsSnapshot) -> Unit = {},
) {
    sealed interface Phase {
        data object Idle : Phase
        data object Connecting : Phase
        data class Active(val speaking: Boolean) : Phase
        data class Failed(val message: String) : Phase
    }

    private val appContext = context.applicationContext
    private val audio = PhoneAudioEngine(appContext)
    private val wsClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    private val sessionDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            runnable.run()
        }, "EluvixPhone-Session").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + sessionDispatcher)

    private val _phase = MutableStateFlow<Phase>(Phase.Idle)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    val speakerphone: StateFlow<Boolean> = audio.speakerphone

    private val _routeInfo = MutableStateFlow<PhoneServerMessage.AgentRoute?>(null)
    val routeInfo: StateFlow<PhoneServerMessage.AgentRoute?> = _routeInfo.asStateFlow()

    private val _transcripts = MutableStateFlow<List<TranscriptLine>>(emptyList())
    val transcripts: StateFlow<List<TranscriptLine>> = _transcripts.asStateFlow()

    private val _stagedApproval = MutableStateFlow<PhoneServerMessage.ApprovalStaged?>(null)
    val stagedApproval: StateFlow<PhoneServerMessage.ApprovalStaged?> = _stagedApproval.asStateFlow()

    private val _voicemails = MutableStateFlow<List<VoicemailItem>>(emptyList())
    val voicemails: StateFlow<List<VoicemailItem>> = _voicemails.asStateFlow()

    @Volatile private var activeWs: WebSocket? = null
    @Volatile private var encoder: PhoneOpusEncoder? = null
    @Volatile private var decoder: PhoneOpusDecoder? = null
    @Volatile private var discardingAudio = false
    private val preReadyQueue = ArrayBlockingQueue<ByteArray>(160)
    @Volatile private var preReadySpeechSeen = false

    init {
        audio.onUplinkFrame = { pcm -> handleUplink(pcm) }
        audio.onFailure = { scope.launch { fail("Microphone unavailable") } }
    }

    fun start() {
        if (_phase.value == Phase.Connecting || _phase.value is Phase.Active) return
        _phase.value = Phase.Connecting
        _isMuted.value = false
        _transcripts.value = emptyList()
        _routeInfo.value = null
        _stagedApproval.value = null
        discardingAudio = false
        preReadyQueue.clear()
        preReadySpeechSeen = false
        audio.isMuted = false

        scope.launch {
            val watchHost = settings.watchGatewayHost.value
            val voiceToken = ensureVoiceToken(watchHost)
            if (voiceToken.isNullOrBlank()) {
                fail("Sign in to Eluvix Brain or pair WatchTalk first")
                return@launch
            }
            PhoneCallForegroundService.sync(appContext, true)

            // Launch WebSocket handshake & pre-warm native libopus while AudioEngine initializes on IO.
            val wsUrl = PhoneWireProtocol.buildWsUrl(watchHost)
            val ackWav = restClient.fetchAcknowledgmentWav(
                watchHost,
                voiceToken,
                settings.effectiveVoiceId() ?: "af_heart",
            )
            openSocket(wsUrl, voiceToken, ackPlayed = ackWav != null)

            val audioOk = withContext(Dispatchers.IO) { audio.start() }
            if (!audioOk) {
                fail("Audio hardware unavailable")
                return@launch
            }
            if (ackWav != null) {
                audio.enqueueWavClip(ackWav)
            }
            if (encoder == null) encoder = PhoneOpusEncoder(PhoneWireProtocol.UPLINK_SAMPLE_RATE)
            if (decoder == null) decoder = PhoneOpusDecoder(PhoneWireProtocol.DOWNLINK_SAMPLE_RATE)
        }
    }

    private suspend fun ensureVoiceToken(watchHost: String): String? {
        val existing = settings.watchVoiceToken.value.trim()
        if (existing.isNotEmpty()) return existing
        val brainToken = settings.brainToken.value.trim()
        if (brainToken.isEmpty()) return null
        return runCatching {
            val issued = brainApi.issueWatchPairingCode(
                baseUrl = settings.brainUrl.value,
                token = brainToken,
                deviceLabel = Build.MODEL ?: "Android Phone",
                ttlSeconds = 90,
            )
            val targetHost = issued.tunnelUrl ?: issued.tailnetUrl ?: watchHost
            val redeemed = restClient.redeemPairing(
                gatewayHostOrUrl = targetHost,
                code = issued.code,
                deviceModel = Build.MODEL ?: "Android Phone",
            )
            settings.saveWatchVoiceToken(redeemed.token)
            if (settings.tenantId.value.isBlank()) settings.saveTenantId(redeemed.userId)
            redeemed.token
        }.getOrNull()
    }

    private fun openSocket(wsUrl: String, token: String, ackPlayed: Boolean) {
        activeWs?.cancel()
        val req = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer $token")
            .build()
        activeWs = wsClient.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val start = PhoneClientMessages.sessionStart(
                        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                        osVersion = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString(),
                        appVersion = "0.3.0",
                        voice = settings.selectedVoiceId.value,
                        tier = settings.selectedTier.value,
                        acknowledged = ackPlayed,
                    )
                    webSocket.send(start)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val msg = PhoneServerMessage.decode(text) ?: return
                    scope.launch { handleServerControl(msg) }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val raw = bytes.toByteArray()
                    scope.launch { handleDownlink(raw) }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    scope.launch { cleanupToIdle() }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    scope.launch {
                        val detail = response?.let { "HTTP ${it.code}" } ?: t.javaClass.simpleName
                        fail("Connection failed ($detail)")
                    }
                }
            },
        )
    }

    private fun handleServerControl(msg: PhoneServerMessage) {
        when (msg) {
            is PhoneServerMessage.SessionReady -> {
                msg.voices?.let { settings.updateCatalog(it) }
                discardingAudio = false
                if (encoder == null) encoder = PhoneOpusEncoder(msg.uplinkSampleRate)
                if (decoder == null) decoder = PhoneOpusDecoder(msg.downlinkSampleRate)
                _phase.value = Phase.Active(speaking = false)
            }
            PhoneServerMessage.AgentSpeakingStarted -> {
                discardingAudio = false
                audio.beginAgentTurn()
                _phase.value = Phase.Active(speaking = true)
            }
            is PhoneServerMessage.AgentSpeakingStopped -> {
                audio.endAgentTurn()
                if (_phase.value is Phase.Active) _phase.value = Phase.Active(speaking = false)
            }
            PhoneServerMessage.PlaybackClear -> {
                discardingAudio = true
                audio.clearPlayback()
                decoder?.reset()
                if (_phase.value is Phase.Active) _phase.value = Phase.Active(speaking = false)
            }
            is PhoneServerMessage.Transcript -> {
                if (msg.text.isNotBlank() && msg.isFinal) {
                    val line = TranscriptLine(msg.role, msg.text.trim())
                    _transcripts.value = (_transcripts.value + line).takeLast(40)
                }
            }
            is PhoneServerMessage.AgentRoute -> _routeInfo.value = msg
            is PhoneServerMessage.ApprovalStaged -> _stagedApproval.value = msg
            is PhoneServerMessage.ApprovalResult -> {
                if (_stagedApproval.value?.approvalId == msg.approvalId) {
                    _stagedApproval.value = null
                }
            }
            is PhoneServerMessage.ComplicationsUpdate -> onComplications(msg.snapshot)
            is PhoneServerMessage.SessionEnd -> cleanupToIdle()
            is PhoneServerMessage.ErrorMessage -> if (msg.fatal) fail("Server error (${msg.code})")
            is PhoneServerMessage.Unknown -> Unit
        }
    }

    private fun handleUplink(pcm: ByteArray) {
        if (_isMuted.value) return
        val phase = _phase.value
        if (phase == Phase.Connecting) {
            if (!preReadySpeechSeen && pcm.all { it.toInt() == 0 }) return
            preReadySpeechSeen = true
            val copy = pcm.copyOf()
            if (!preReadyQueue.offer(copy)) {
                preReadyQueue.poll()
                preReadyQueue.offer(copy)
            }
            return
        }
        if (phase !is Phase.Active) return
        while (true) {
            val early = preReadyQueue.poll() ?: break
            sendUplinkPcm(early)
        }
        sendUplinkPcm(pcm)
    }

    private fun sendUplinkPcm(pcm: ByteArray) {
        val enc = encoder ?: return
        val ws = activeWs ?: return
        for (packet in enc.encode(pcm)) {
            ws.send(packet.toByteString(0, packet.size))
        }
    }

    private fun handleDownlink(bytes: ByteArray) {
        if (_phase.value !is Phase.Active || discardingAudio) return
        val pcm = decoder?.decode(bytes) ?: return
        audio.enqueueDownlinkPcm(pcm)
    }

    fun toggleMute() {
        val next = !_isMuted.value
        _isMuted.value = next
        audio.isMuted = next
    }

    fun toggleSpeakerphone() {
        audio.setSpeakerphone(!audio.speakerphone.value)
    }

    fun decideStagedApproval(approvalId: String, approved: Boolean) {
        val staged = _stagedApproval.value
        if (staged != null && !staged.voiceApprovable && approved) return
        activeWs?.send(PhoneClientMessages.approvalDecide(approvalId, if (approved) "approved" else "rejected"))
    }

    fun refreshVoicemails() {
        val tok = settings.watchVoiceToken.value
        if (tok.isBlank()) return
        scope.launch {
            _voicemails.value = restClient.fetchVoicemails(settings.watchGatewayHost.value, tok)
        }
    }

    fun end() {
        val ws = activeWs
        activeWs = null
        ws?.send(PhoneClientMessages.sessionEnd())
        scope.launch {
            delay(250)
            ws?.close(1000, null)
            cleanupToIdle()
        }
    }

    private fun fail(message: String) {
        activeWs?.cancel()
        activeWs = null
        releaseMedia()
        _phase.value = Phase.Failed(message)
        PhoneCallForegroundService.sync(appContext, false)
    }

    private fun cleanupToIdle() {
        activeWs = null
        releaseMedia()
        _phase.value = Phase.Idle
        PhoneCallForegroundService.sync(appContext, false)
    }

    private fun releaseMedia() {
        preReadyQueue.clear()
        preReadySpeechSeen = false
        audio.stop()
        encoder?.close()
        encoder = null
        decoder?.close()
        decoder = null
    }
}
