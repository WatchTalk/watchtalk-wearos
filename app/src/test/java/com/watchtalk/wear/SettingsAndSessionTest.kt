package com.watchtalk.wear

import com.watchtalk.wear.audio.AudioEngining
import com.watchtalk.wear.complication.ComplicationSnapshotStore
import com.watchtalk.wear.haptics.WristHaptics
import com.watchtalk.wear.network.AcknowledgmentDownload
import com.watchtalk.wear.network.AgentSocketing
import com.watchtalk.wear.network.ApiRequestException
import com.watchtalk.wear.network.ComplicationsSnapshot
import com.watchtalk.wear.network.OkHttpWatchTalkApi
import com.watchtalk.wear.network.OpeningDownload
import com.watchtalk.wear.network.OpeningSource
import com.watchtalk.wear.network.PairingRedeemResponse
import com.watchtalk.wear.network.SocketEvent
import com.watchtalk.wear.network.VoiceList
import com.watchtalk.wear.network.Voicemail
import com.watchtalk.wear.network.WatchTalkApiClient
import com.watchtalk.wear.protocol.AudioFormats
import com.watchtalk.wear.protocol.ClientInfo
import com.watchtalk.wear.protocol.ClientMessage
import com.watchtalk.wear.protocol.ServerMessage
import com.watchtalk.wear.session.AcknowledgmentStore
import com.watchtalk.wear.session.CallFailure
import com.watchtalk.wear.session.ServerStatusController
import com.watchtalk.wear.session.SessionController
import com.watchtalk.wear.settings.BuildPrefillValues
import com.watchtalk.wear.settings.InMemoryPreferencesStore
import com.watchtalk.wear.settings.InMemorySecretStore
import com.watchtalk.wear.settings.ServerConfigResult
import com.watchtalk.wear.settings.ServerConfiguration
import com.watchtalk.wear.settings.ServerRoute
import com.watchtalk.wear.settings.ServerSettings
import com.watchtalk.wear.settings.VoiceSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsAndSessionTest {

    @Test
    fun serverConfigurationEnforcesWssExceptLoopbackAndRedactsSecrets() {
        assertTrue(ServerConfiguration.load("wss://agent.example.com/ws", "tok") is ServerConfigResult.Success)
        assertTrue(ServerConfiguration.load("ws://localhost:8000/ws", "tok") is ServerConfigResult.Success)
        assertTrue(ServerConfiguration.load("ws://10.0.2.2:8000/ws", "tok") is ServerConfigResult.Success)

        val remoteInsecure = ServerConfiguration.load("ws://agent.example.com/ws", "tok")
        assertEquals(
            ServerConfiguration.LoadError.INVALID_URL,
            (remoteInsecure as ServerConfigResult.Failure).error
        )

        val partialAccess = ServerConfiguration.load("wss://agent.example.com/ws", "tok", "id-only", "")
        assertEquals(
            ServerConfiguration.LoadError.INCOMPLETE_ACCESS_TOKEN,
            (partialAccess as ServerConfigResult.Failure).error
        )

        val full = (ServerConfiguration.load(
            "wss://agent.example.com/ws",
            "super-secret-token",
            "cf-id",
            "cf-secret"
        ) as ServerConfigResult.Success).config
        assertFalse(full.toString().contains("super-secret-token"))
        assertFalse(full.toString().contains("cf-secret"))
        val req = full.upgradeRequest()
        assertEquals("Bearer super-secret-token", req.header("Authorization"))
        assertEquals("cf-id", req.header("CF-Access-Client-Id"))
        assertEquals("cf-secret", req.header("CF-Access-Client-Secret"))
    }

    @Test
    fun buildPrefillImportsOncePerFingerprint() {
        val settings = ServerSettings(InMemoryPreferencesStore(), InMemorySecretStore())
        settings.importBuildValuesIfNeeded(
            BuildPrefillValues(
                serverUrl = "wss://tail.example.ts.net/ws",
                serverToken = "tok1",
                tunnelUrl = "wss://tunnel.example.com/ws",
                accessClientId = "cid",
                accessClientSecret = "csec",
            )
        )
        assertTrue(settings.isConfigured(ServerRoute.TAILNET))
        assertTrue(settings.isConfigured(ServerRoute.TUNNEL))

        // Clearing on watch must not be overwritten by the same build fingerprint.
        settings.save(com.watchtalk.wear.settings.RouteDetails(), ServerRoute.TAILNET)
        settings.importBuildValuesIfNeeded(
            BuildPrefillValues(
                serverUrl = "wss://tail.example.ts.net/ws",
                serverToken = "tok1",
            )
        )
        assertFalse(settings.isConfigured(ServerRoute.TAILNET))
    }

    @Test
    fun sessionLifecycleBargeInAndReconnect() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val fakeSocket = FakeSocket()
        val fakeAudio = FakeAudioEngine()
        val prefs = InMemoryPreferencesStore()
        val settings = ServerSettings(prefs, InMemorySecretStore())
        settings.save(
            com.watchtalk.wear.settings.RouteDetails(
                url = "wss://agent.example.com/ws",
                token = "secret",
            ),
            ServerRoute.TAILNET,
        )

        val controller = SessionController(
            scope = scope,
            socket = fakeSocket,
            audio = fakeAudio,
            api = FakeApi(),
            clientInfo = ClientInfo("WatchTalk", "0.1.0", "wearOS", "14", "Watch"),
            voices = VoiceSettings(prefs),
            audioCodecs = emptyList(), // test PCM path cleanly
            configurationProvider = { settings.configuration() },
        )

        controller.start()
        runCurrent()
        assertEquals(SessionController.Phase.Connecting, controller.phase.value)
        assertTrue(fakeAudio.isRunning)

        fakeSocket.emit(SocketEvent.Opened(isDirectNetwork = true))
        runCurrent()
        assertEquals(1, fakeSocket.sentMessages.size)
        assertTrue(fakeSocket.sentMessages.first() is ClientMessage.SessionStart)

        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.SessionReady(
                    sessionId = "s-1",
                    audio = AudioFormats.VERSION_1,
                    transcripts = true,
                    resumeToken = "res-1",
                )
            )
        )
        runCurrent()
        assertEquals(
            SessionController.Phase.Active(SessionController.Activity.LISTENING),
            controller.phase.value
        )

        // Agent speaks, sends PCM frame, then playback.clear arrives on barge-in.
        fakeSocket.emit(SocketEvent.Control(ServerMessage.AgentSpeakingStarted))
        runCurrent()
        assertEquals(1, fakeAudio.beginTurnCount)
        assertEquals(
            SessionController.Phase.Active(SessionController.Activity.AGENT_SPEAKING),
            controller.phase.value
        )

        val pcm24kFrame = ByteArray(960) // 20 ms @ 24 kHz
        fakeSocket.emit(SocketEvent.Audio(pcm24kFrame))
        runCurrent()
        assertEquals(1, fakeAudio.enqueuedFrames)

        fakeSocket.emit(SocketEvent.Control(ServerMessage.AgentSpeakingStopped("done")))
        runCurrent()
        assertEquals(1, fakeAudio.endTurnCount)
        assertEquals(
            SessionController.Phase.Active(SessionController.Activity.LISTENING),
            controller.phase.value
        )

        fakeSocket.emit(SocketEvent.Control(ServerMessage.AgentSpeakingStarted))
        runCurrent()
        assertEquals(2, fakeAudio.beginTurnCount)
        fakeSocket.emit(SocketEvent.Control(ServerMessage.PlaybackClear))
        runCurrent()
        assertEquals(1, fakeAudio.clearCount)
        assertEquals(
            SessionController.Phase.Active(SessionController.Activity.LISTENING),
            controller.phase.value
        )

        // Frames arriving between playback.clear and next agent.speaking.started are discarded (SPEC §6.8).
        fakeSocket.emit(SocketEvent.Audio(pcm24kFrame))
        runCurrent()
        assertEquals(1, fakeAudio.enqueuedFrames)

        // Simulate unexpected socket drop during active call -> auto-reconnects with ResumeInfo!
        fakeSocket.emit(SocketEvent.Failed(httpStatus = null, errorName = "EOFException"))
        runCurrent()
        assertEquals(
            SessionController.Phase.Active(SessionController.Activity.RECONNECTING),
            controller.phase.value
        )
        assertEquals(2, fakeSocket.openCount)

        fakeSocket.emit(SocketEvent.Opened(isDirectNetwork = false))
        runCurrent()
        val resumeStart = fakeSocket.sentMessages.last() as ClientMessage.SessionStart
        assertEquals("s-1", resumeStart.resume?.sessionId)
        assertEquals("res-1", resumeStart.resume?.token)

        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.SessionReady(
                    sessionId = "s-1",
                    audio = AudioFormats.VERSION_1,
                    resumeToken = "res-2",
                    resumed = true,
                )
            )
        )
        runCurrent()
        assertEquals(
            SessionController.Phase.Active(SessionController.Activity.LISTENING),
            controller.phase.value
        )

        // User taps End
        controller.end()
        runCurrent()
        assertTrue(fakeSocket.sentMessages.last() is ClientMessage.SessionEnd)
        advanceTimeBy(SessionController.HANGUP_WAIT_MS + 50)
        runCurrent()
        assertEquals(SessionController.Phase.Idle, controller.phase.value)
        assertFalse(fakeAudio.isRunning)
    }

    @Test
    fun http401FailsImmediatelyWithTokenRejected() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val fakeSocket = FakeSocket()
        val fakeAudio = FakeAudioEngine()
        val prefs = InMemoryPreferencesStore()
        val settings = ServerSettings(prefs, InMemorySecretStore())
        settings.save(
            com.watchtalk.wear.settings.RouteDetails(
                url = "wss://agent.example.com/ws",
                token = "bad",
            ),
            ServerRoute.TAILNET,
        )

        val controller = SessionController(
            scope = scope,
            socket = fakeSocket,
            audio = fakeAudio,
            api = FakeApi(),
            clientInfo = ClientInfo("WatchTalk", "0.1.0", "wearOS", "14", "Watch"),
            voices = VoiceSettings(prefs),
            configurationProvider = { settings.configuration() },
        )

        controller.start()
        runCurrent()
        fakeSocket.emit(SocketEvent.Failed(httpStatus = 401, errorName = "ProtocolException"))
        runCurrent()

        assertEquals(
            SessionController.Phase.Failed(CallFailure.TOKEN_REJECTED, "HTTP 401"),
            controller.phase.value
        )
    }

    @Test
    fun eluvixTierPersistsAndAgentRouteUpdatesCallState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val fakeSocket = FakeSocket()
        val fakeAudio = FakeAudioEngine()
        val prefs = InMemoryPreferencesStore()
        val settings = ServerSettings(prefs, InMemorySecretStore())
        settings.save(
            com.watchtalk.wear.settings.RouteDetails(
                url = "wss://agent.example.com/ws",
                token = "secret",
            ),
            ServerRoute.TAILNET,
        )

        val voices = VoiceSettings(prefs)
        voices.selectTier("eluvix/heavy-reasoning")
        assertEquals("eluvix/heavy-reasoning", VoiceSettings(prefs).selectedTier.value)

        val controller = SessionController(
            scope = scope,
            socket = fakeSocket,
            audio = fakeAudio,
            api = FakeApi(),
            clientInfo = ClientInfo("WatchTalk", "0.1.0", "wearOS", "14", "Watch"),
            voices = voices,
            audioCodecs = emptyList(),
            configurationProvider = { settings.configuration() },
        )

        controller.start()
        runCurrent()
        fakeSocket.emit(SocketEvent.Opened(isDirectNetwork = true))
        runCurrent()

        val startMsg = fakeSocket.sentMessages.first() as ClientMessage.SessionStart
        assertEquals("eluvix/heavy-reasoning", startMsg.tier)

        val route = ServerMessage.AgentRoute(
            upstream = "anthropic",
            model = "claude-sonnet",
            tier = "eluvix/heavy-reasoning",
            local = false,
            costUsd = 0.012,
        )
        fakeSocket.emit(SocketEvent.Control(route))
        runCurrent()
        assertEquals(route, controller.routeInfo.value)

        controller.end()
        runCurrent()
        advanceTimeBy(SessionController.HANGUP_WAIT_MS + 50)
        runCurrent()
        assertNull(controller.routeInfo.value)
    }

    @Test
    fun buildPairingUrlMeshDetectionAndApplyPairing() {
        assertEquals(
            "https://watch.example.com/pair",
            ServerConfiguration.buildPairingUrl("watch.example.com")
        )
        assertEquals(
            "https://watch.example.com:8443/pair",
            ServerConfiguration.buildPairingUrl("wss://watch.example.com:8443/ws")
        )
        assertEquals(
            "http://127.0.0.1:8765/pair",
            ServerConfiguration.buildPairingUrl("127.0.0.1:8765")
        )
        assertNull(ServerConfiguration.buildPairingUrl("http://remote.example.com"))

        val tailnet = (ServerConfiguration.load("wss://axonwall.tail123.ts.net/ws", "tok") as ServerConfigResult.Success).config
        val meshIp = (ServerConfiguration.load("wss://100.64.0.12:8443/ws", "tok") as ServerConfigResult.Success).config
        val wan = (ServerConfiguration.load("wss://watch.example.com/ws", "tok") as ServerConfigResult.Success).config
        assertTrue(tailnet.isMeshTarget)
        assertTrue(meshIp.isMeshTarget)
        assertFalse(wan.isMeshTarget)

        val prefs = InMemoryPreferencesStore()
        val settings = ServerSettings(prefs, InMemorySecretStore())
        val err = settings.applyPairing(
            PairingRedeemResponse(
                userId = "alice",
                displayName = "Alice",
                deviceId = "dev_1",
                token = "watch-bearer-token-value-1234567890",
                tailnetUrl = "wss://watch.mesh.axonwall.local/ws",
                tunnelUrl = "wss://watch.axonwall.com/ws",
                accessClientId = "cf-id",
                accessClientSecret = "cf-sec",
            ),
            rawHost = "watch.axonwall.com",
        )
        assertNull(err)
        assertEquals(ServerRoute.TAILNET, settings.activeRoute.value)
        assertEquals("alice", settings.pairedUser.value)
        assertEquals("watch.axonwall.com", settings.gatewayHost.value)
        assertEquals("wss://watch.mesh.axonwall.local/ws", settings.details(ServerRoute.TAILNET).url)
        assertEquals("cf-id", settings.details(ServerRoute.TUNNEL).accessClientId)
        assertEquals("cf-sec", settings.details(ServerRoute.TUNNEL).accessClientSecret)
    }

    @Test
    fun stagedApprovalDecideAndClearLifecycle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val fakeSocket = FakeSocket()
        val prefs = InMemoryPreferencesStore()
        val settings = ServerSettings(prefs, InMemorySecretStore())
        settings.save(
            com.watchtalk.wear.settings.RouteDetails(
                url = "wss://agent.example.com/ws",
                token = "secret",
            ),
            ServerRoute.TAILNET,
        )
        val complications = mutableListOf<ComplicationsSnapshot>()
        val controller = SessionController(
            scope = scope,
            socket = fakeSocket,
            audio = FakeAudioEngine(),
            api = FakeApi(),
            clientInfo = ClientInfo("WatchTalk", "0.1.0", "wearOS", "14", "Watch"),
            voices = VoiceSettings(prefs),
            audioCodecs = emptyList(),
            configurationProvider = { settings.configuration() },
            onComplicationsUpdated = { complications += it },
        )

        // Negative control: deciding outside an active call sends nothing.
        controller.decideApproval("appr-1", approved = true)
        assertTrue(fakeSocket.sentMessages.isEmpty())

        controller.start()
        runCurrent()
        fakeSocket.emit(SocketEvent.Opened(isDirectNetwork = true))
        runCurrent()
        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.SessionReady(
                    sessionId = "s-1",
                    audio = AudioFormats.VERSION_1,
                    resumeToken = "res-1",
                )
            )
        )
        runCurrent()
        assertNull(controller.stagedApproval.value)

        val staged = ServerMessage.ApprovalStaged(
            approvalId = "appr-1",
            kind = "delegate-work",
            title = "Delegate: fix the flaky test",
            voiceApprovable = true,
        )
        fakeSocket.emit(SocketEvent.Control(staged))
        runCurrent()
        assertEquals(staged, controller.stagedApproval.value)

        controller.decideApproval("appr-1", approved = true)
        val decide = fakeSocket.sentMessages.last() as ClientMessage.ApprovalDecide
        assertEquals("appr-1", decide.approvalId)
        assertEquals("approved", decide.decision)
        // Banner stays until the server confirms with approval.result.
        assertEquals(staged, controller.stagedApproval.value)

        // Negative control: a result for a different approval must not clear.
        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.ApprovalResult(
                    approvalId = "appr-other",
                    decision = "approved",
                    ok = true,
                )
            )
        )
        runCurrent()
        assertEquals(staged, controller.stagedApproval.value)

        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.ApprovalResult(
                    approvalId = "appr-1",
                    decision = "approved",
                    ok = true,
                    status = "executed",
                )
            )
        )
        runCurrent()
        assertNull(controller.stagedApproval.value)

        // complications.update forwards a snapshot to the store callback.
        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.ComplicationsUpdate(
                    clusterShield = "amber",
                    pendingApprovals = 1,
                    nextCommitment = "Dentist 3pm",
                    shortText = "WARN",
                    updatedAt = "2026-12-27T13:55:00Z",
                )
            )
        )
        runCurrent()
        assertEquals(
            listOf(
                ComplicationsSnapshot(
                    clusterShield = "amber",
                    pendingApprovals = 1,
                    nextCommitment = "Dentist 3pm",
                    shortText = "WARN",
                    updatedAt = "2026-12-27T13:55:00Z",
                )
            ),
            complications,
        )

        // Hanging up with a staged approval clears it on return to Idle.
        fakeSocket.emit(SocketEvent.Control(staged))
        runCurrent()
        assertEquals(staged, controller.stagedApproval.value)
        controller.end()
        runCurrent()
        advanceTimeBy(SessionController.HANGUP_WAIT_MS + 50)
        runCurrent()
        assertEquals(SessionController.Phase.Idle, controller.phase.value)
        assertNull(controller.stagedApproval.value)
    }

    @Test
    fun complicationSnapshotStoreRoundTripAndCorruption() {
        val prefs = InMemoryPreferencesStore()
        val store = ComplicationSnapshotStore(prefs)
        assertNull(store.load())

        val snapshot = ComplicationsSnapshot(
            clusterShield = "red",
            pendingApprovals = 3,
            nextCommitment = "Standup 9am",
            shortText = "ALRT",
            updatedAt = "2026-12-27T13:55:00Z",
            tenantId = "josh",
        )
        store.save(snapshot)
        assertEquals(snapshot, store.load())
        assertEquals(snapshot, ComplicationSnapshotStore(prefs).load())

        store.clear()
        assertNull(store.load())

        // Negative control: corrupt persisted JSON loads as no snapshot.
        prefs.putString(ComplicationSnapshotStore.KEY, "{not json")
        assertNull(store.load())
    }

    @Test
    fun unpairAndClearAllPurgeComplicationSnapshot() {
        val prefs = InMemoryPreferencesStore()
        val settings = ServerSettings(prefs, InMemorySecretStore())
        val store = ComplicationSnapshotStore(prefs)
        settings.applyPairing(
            PairingRedeemResponse(
                userId = "josh",
                token = "watch-bearer-token-value-1234567890",
                tailnetUrl = "wss://watch.mesh.example.local/ws",
            )
        )
        store.save(ComplicationsSnapshot(clusterShield = "amber", pendingApprovals = 1))
        assertTrue(store.load() != null)

        settings.unpair()
        assertNull(store.load())
        assertNull(settings.pairedUser.value)
        assertFalse(settings.isConfigured(ServerRoute.TAILNET))

        // Re-pairing to another tenant also purges the previous snapshot.
        store.save(ComplicationsSnapshot(clusterShield = "green"))
        settings.applyPairing(
            PairingRedeemResponse(
                userId = "mom",
                token = "watch-bearer-token-value-0987654321",
                tailnetUrl = "wss://watch.mesh.example.local/ws",
            )
        )
        assertNull(store.load())
        assertEquals("mom", settings.pairedUser.value)

        store.save(ComplicationsSnapshot(clusterShield = "red"))
        settings.clearAll()
        assertNull(store.load())
        assertNull(settings.pairedUser.value)
        assertEquals("", settings.gatewayHost.value)
    }

    @Test
    fun serverStatusRefreshesComplicationsBestEffort() = runTest {
        val prefs = InMemoryPreferencesStore()
        val settings = ServerSettings(prefs, InMemorySecretStore())
        settings.save(
            com.watchtalk.wear.settings.RouteDetails(
                url = "wss://agent.example.com/ws",
                token = "secret",
            ),
            ServerRoute.TAILNET,
        )
        val api = FakeApi()
        val received = mutableListOf<ComplicationsSnapshot>()
        val status = ServerStatusController(
            scope = TestScope(StandardTestDispatcher(testScheduler)),
            api = api,
            voices = VoiceSettings(prefs),
            acknowledgments = AcknowledgmentStore(),
            configurationProvider = { settings.configuration() },
            onComplicationsUpdated = { received += it },
        )

        status.checkOnce()
        assertEquals(ServerStatusController.Status.Live, status.status.value)
        assertEquals(listOf(api.complicationsSnapshot), received)

        // Negative control: a failing complications endpoint (older server)
        // must not mark the server down or drop the callback contract.
        api.complicationsError = ApiRequestException.NotFound()
        status.checkOnce()
        assertEquals(ServerStatusController.Status.Live, status.status.value)
        assertEquals(1, received.size)
    }

    @Test
    fun complicationsApiParsesCamelAndSnakeCase() {
        val server = MockWebServer()
        server.start()
        try {
            val config = (ServerConfiguration.load(
                "ws://localhost:${server.port}/ws",
                "tok-123",
            ) as ServerConfigResult.Success).config
            val api = OkHttpWatchTalkApi()

            // Brain shape: camelCase.
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """{"clusterShield":"amber","pendingApprovals":2,"nextCommitment":"Dentist 3pm","shortText":"WARN","updatedAt":"2026-12-27T13:55:00Z","tenantId":"josh"}"""
                    )
            )
            val camel = runBlocking { api.complications(config) }
            assertEquals("amber", camel.clusterShield)
            assertEquals(2, camel.pendingApprovals)
            assertEquals("Dentist 3pm", camel.nextCommitment)
            assertEquals("WARN", camel.shortText)
            assertEquals("josh", camel.tenantId)
            val request = server.takeRequest()
            assertEquals("/complications", request.path)
            assertEquals("Bearer tok-123", request.getHeader("Authorization"))

            // Proxy shape: snake_case fallback.
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """{"cluster_shield":"red","pending_approvals":1,"next_commitment":"Standup 9am","short_text":"ALRT","updated_at":"2026-12-27T14:00:00Z","tenant_id":"mom"}"""
                    )
            )
            val snake = runBlocking { api.complications(config) }
            assertEquals("red", snake.clusterShield)
            assertEquals(1, snake.pendingApprovals)
            assertEquals("Standup 9am", snake.nextCommitment)
            assertEquals("mom", snake.tenantId)

            // Negative control: rejected token surfaces as Rejected.
            server.enqueue(MockResponse().setResponseCode(401))
            try {
                runBlocking { api.complications(config) }
                fail("expected ApiRequestException.Rejected")
            } catch (e: ApiRequestException.Rejected) {
                assertEquals(401, e.status)
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun buildPairingUrlMeshParity() {
        // Cleartext to mesh/CGNAT suffixes is refused (audit H2).
        assertNull(ServerConfiguration.buildPairingUrl("ws://100.64.0.42:8765/ws"))
        assertNull(ServerConfiguration.buildPairingUrl("http://watch.tailnet.ts.net:8765"))
        assertEquals(
            "https://watch.tailnet.ts.net:8765/pair",
            ServerConfiguration.buildPairingUrl("watch.tailnet.ts.net:8765"),
        )
        assertNull(ServerConfiguration.buildPairingUrl("http://evil.example.com:8765"))
    }

    @Test
    fun fifoStagedApprovalQueueDuplicateTapExpiryAndHaptics() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val fakeSocket = FakeSocket()
        val haptics = RecordingHaptics()
        val prefs = InMemoryPreferencesStore()
        val settings = ServerSettings(prefs, InMemorySecretStore())
        settings.save(
            com.watchtalk.wear.settings.RouteDetails(
                url = "wss://agent.example.com/ws",
                token = "secret",
            ),
            ServerRoute.TAILNET,
        )
        var nowMs = 1_700_000_000_000L
        val controller = SessionController(
            scope = scope,
            socket = fakeSocket,
            audio = FakeAudioEngine(),
            api = FakeApi(),
            clientInfo = ClientInfo("WatchTalk", "0.3.0", "wearOS", "14", "Watch"),
            voices = VoiceSettings(prefs),
            audioCodecs = emptyList(),
            configurationProvider = { settings.configuration() },
            haptics = haptics,
            clockMs = { nowMs },
        )

        controller.start()
        runCurrent()
        fakeSocket.emit(SocketEvent.Opened(isDirectNetwork = true))
        runCurrent()
        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.SessionReady(
                    sessionId = "s-fifo",
                    audio = AudioFormats.VERSION_1,
                    resumeToken = "res-1",
                )
            )
        )
        runCurrent()
        assertEquals(1, haptics.connectedCount)

        val appr1 = ServerMessage.ApprovalStaged(
            approvalId = "appr-1",
            kind = "delegate-work",
            title = "First task",
            voiceApprovable = true,
        )
        val appr2 = ServerMessage.ApprovalStaged(
            approvalId = "appr-2",
            kind = "delegate-work",
            title = "Second task",
            voiceApprovable = true,
        )
        fakeSocket.emit(SocketEvent.Control(appr1))
        fakeSocket.emit(SocketEvent.Control(appr2))
        runCurrent()

        assertEquals(listOf("appr-1", "appr-2"), controller.stagedApprovals.value.map { it.approvalId })
        assertEquals("appr-1", controller.stagedApproval.value?.approvalId)
        assertEquals(listOf(true, true), haptics.stagedEvents)

        // Rapid double-tap on appr-1 only sends one wire decision and locks the ID.
        controller.decideApproval("appr-1", approved = true)
        controller.decideApproval("appr-1", approved = true)
        val decideFrames = fakeSocket.sentMessages.filterIsInstance<ClientMessage.ApprovalDecide>()
        assertEquals(1, decideFrames.size)
        assertEquals("appr-1", decideFrames.first().approvalId)
        assertTrue("appr-1" in controller.decidingApprovalIds.value)
        assertEquals(1, haptics.tapCount)

        // Server confirms appr-1 -> pops head, promotes appr-2.
        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.ApprovalResult(
                    approvalId = "appr-1",
                    decision = "approved",
                    ok = true,
                    status = "approved",
                )
            )
        )
        runCurrent()
        assertFalse("appr-1" in controller.decidingApprovalIds.value)
        assertEquals(listOf("appr-2"), controller.stagedApprovals.value.map { it.approvalId })
        assertEquals("appr-2", controller.stagedApproval.value?.approvalId)
        assertEquals("Approved", controller.approvalFeedback.value)
        assertEquals(listOf(true), haptics.resultEvents)

        // Passkey-only approval never sends a wire decision and can be dismissed locally.
        val phoneOnly = ServerMessage.ApprovalStaged(
            approvalId = "appr-phone",
            kind = "firewall-rule",
            title = "Open WAN port",
            voiceApprovable = false,
        )
        fakeSocket.emit(SocketEvent.Control(phoneOnly))
        runCurrent()
        assertEquals(listOf(true, true, false), haptics.stagedEvents)
        controller.decideApproval("appr-phone", approved = true)
        assertEquals(1, fakeSocket.sentMessages.filterIsInstance<ClientMessage.ApprovalDecide>().size)
        controller.dismissPasskeyNotice("appr-phone")
        assertEquals(listOf("appr-2"), controller.stagedApprovals.value.map { it.approvalId })

        // Expired staged approval is pruned immediately.
        val expiredIso = java.time.Instant.ofEpochMilli(nowMs - 5_000L).toString()
        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.ApprovalStaged(
                    approvalId = "appr-expired",
                    kind = "delegate-work",
                    title = "Stale task",
                    voiceApprovable = true,
                    expiresAt = expiredIso,
                )
            )
        )
        runCurrent()
        assertEquals(listOf("appr-2"), controller.stagedApprovals.value.map { it.approvalId })

        controller.end()
        runCurrent()
        advanceTimeBy(SessionController.HANGUP_WAIT_MS + 50)
        runCurrent()
    }

    @Test
    fun passkeyApprovalCanBeRejectedFromWristAndFailedSendUnlocks() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val fakeSocket = FakeSocket()
        val prefs = InMemoryPreferencesStore()
        val settings = ServerSettings(prefs, InMemorySecretStore())
        settings.save(
            com.watchtalk.wear.settings.RouteDetails(
                url = "wss://agent.example.com/ws",
                token = "tok",
            ),
            ServerRoute.TAILNET,
        )
        val controller = SessionController(
            scope = scope,
            socket = fakeSocket,
            audio = FakeAudioEngine(),
            api = FakeApi(),
            clientInfo = ClientInfo("WatchTalk", "0.3.0", "wearOS", "14", "Watch"),
            voices = VoiceSettings(prefs),
            audioCodecs = emptyList(),
            configurationProvider = { settings.configuration() },
        )
        controller.start()
        runCurrent()
        fakeSocket.emit(SocketEvent.Opened(isDirectNetwork = true))
        runCurrent()
        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.SessionReady(
                    sessionId = "s-reject",
                    audio = AudioFormats.VERSION_1,
                    resumeToken = "res-1",
                )
            )
        )
        runCurrent()

        // Unknown id: no blind wire decision.
        controller.decideApproval("appr-ghost", approved = true)
        assertTrue(fakeSocket.sentMessages.filterIsInstance<ClientMessage.ApprovalDecide>().isEmpty())

        // Passkey-only kind: approve refused, reject sent (brain needs
        // no passkey for a rejection).
        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.ApprovalStaged(
                    approvalId = "appr-phone",
                    kind = "firewall-rule",
                    title = "Open WAN port",
                    voiceApprovable = false,
                )
            )
        )
        runCurrent()
        controller.decideApproval("appr-phone", approved = true)
        assertTrue(fakeSocket.sentMessages.filterIsInstance<ClientMessage.ApprovalDecide>().isEmpty())
        controller.decideApproval("appr-phone", approved = false)
        val reject = fakeSocket.sentMessages.filterIsInstance<ClientMessage.ApprovalDecide>().single()
        assertEquals("appr-phone", reject.approvalId)
        assertEquals("rejected", reject.decision)

        // Failed socket send: deciding lock rolls back, feedback shown.
        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.ApprovalResult(
                    approvalId = "appr-phone",
                    decision = "rejected",
                    ok = true,
                    status = "rejected",
                )
            )
        )
        runCurrent()
        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.ApprovalStaged(
                    approvalId = "appr-2",
                    kind = "delegate-work",
                    title = "Second task",
                    voiceApprovable = true,
                )
            )
        )
        runCurrent()
        fakeSocket.failSends = true
        controller.decideApproval("appr-2", approved = true)
        assertFalse("appr-2" in controller.decidingApprovalIds.value)
        assertEquals("Not sent - check connection", controller.approvalFeedback.value)

        controller.end()
        runCurrent()
        advanceTimeBy(SessionController.HANGUP_WAIT_MS + 50)
        runCurrent()
    }

    @Test
    fun reactiveComplicationSnapshotStoreSyncsOnSaveClearAndUnpair() {
        val prefs = InMemoryPreferencesStore()
        val settings = ServerSettings(prefs, InMemorySecretStore())
        val store = ComplicationSnapshotStore(prefs)
        assertNull(store.snapshot.value)

        val snap = ComplicationsSnapshot(
            clusterShield = "amber",
            pendingApprovals = 2,
            nextCommitment = "K3s scrub 4pm",
            shortText = "WARN",
            tenantId = "josh",
        )
        store.save(snap)
        assertEquals(snap, store.snapshot.value)

        store.clear()
        assertNull(store.snapshot.value)

        store.save(snap)
        assertEquals(snap, store.snapshot.value)
        settings.unpair()
        store.refreshFromPrefs()
        assertNull(store.snapshot.value)
    }

    @Test
    fun preReadySpeechFramesAreBufferedAndFlushedInOrderAfterSessionReady() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val fakeSocket = FakeSocket()
        val fakeAudio = FakeAudioEngine()
        val prefs = InMemoryPreferencesStore()
        val settings = ServerSettings(prefs, InMemorySecretStore())
        settings.save(
            com.watchtalk.wear.settings.RouteDetails(
                url = "wss://agent.example.com/ws",
                token = "secret",
            ),
            ServerRoute.TAILNET,
        )

        val controller = SessionController(
            scope = scope,
            socket = fakeSocket,
            audio = fakeAudio,
            api = FakeApi(),
            clientInfo = ClientInfo("WatchTalk", "0.3.0", "wearOS", "17", "Pixel Watch 2"),
            voices = VoiceSettings(prefs),
            audioCodecs = emptyList(), // raw PCM16LE assertions
            configurationProvider = { settings.configuration() },
        )

        controller.start()
        runCurrent()
        assertEquals(SessionController.Phase.Connecting, controller.phase.value)

        // Leading silence (echo-guarded) before speech is ignored.
        fakeAudio.onUplinkFrame?.invoke(ByteArray(640))
        // User speaks immediately after greeting while WebSocket is still connecting.
        val early1 = ByteArray(640) { 1 }
        val early2 = ByteArray(640) { 2 }
        fakeAudio.onUplinkFrame?.invoke(early1)
        fakeAudio.onUplinkFrame?.invoke(early2)
        assertTrue(fakeSocket.sentAudio.isEmpty())

        fakeSocket.emit(SocketEvent.Opened(isDirectNetwork = true))
        runCurrent()
        fakeSocket.emit(
            SocketEvent.Control(
                ServerMessage.SessionReady(
                    sessionId = "s-pre",
                    audio = AudioFormats.VERSION_1,
                    resumeToken = "res-pre",
                )
            )
        )
        runCurrent()

        val live = ByteArray(640) { 3 }
        fakeAudio.onUplinkFrame?.invoke(live)
        assertEquals(3, fakeSocket.sentAudio.size)
        assertEquals(1.toByte(), fakeSocket.sentAudio[0][0])
        assertEquals(2.toByte(), fakeSocket.sentAudio[1][0])
        assertEquals(3.toByte(), fakeSocket.sentAudio[2][0])
    }

    @Test
    fun pendingPairingCodeNormalizesConsumesAndClearsOnApplyOrUnpair() {
        val prefs = InMemoryPreferencesStore()
        val settings = ServerSettings(prefs, InMemorySecretStore())
        assertNull(settings.pendingPairingCode.value)

        settings.setPendingPairingCode(" ab3-x9k ")
        assertEquals("AB3X9K", settings.pendingPairingCode.value)
        assertEquals("AB3X9K", settings.consumePendingPairingCode())
        assertNull(settings.pendingPairingCode.value)
        assertNull(settings.consumePendingPairingCode())

        settings.setPendingPairingCode("zz1-22p")
        settings.applyPairing(
            PairingRedeemResponse(
                userId = "josh",
                token = "watch-bearer-token-value-1234567890",
                tailnetUrl = "wss://watch.eluvix.com/ws",
            ),
            rawHost = "watch.eluvix.com",
        )
        assertNull(settings.pendingPairingCode.value)

        settings.setPendingPairingCode("mm4-88q")
        settings.unpair()
        assertNull(settings.pendingPairingCode.value)
    }
}

private class RecordingHaptics : WristHaptics {
    var connectedCount = 0
    val stagedEvents = mutableListOf<Boolean>()
    var tapCount = 0
    val resultEvents = mutableListOf<Boolean>()

    override fun onCallConnected() {
        connectedCount += 1
    }

    override fun onApprovalStaged(voiceApprovable: Boolean) {
        stagedEvents += voiceApprovable
    }

    override fun onApprovalDecisionTap() {
        tapCount += 1
    }

    override fun onApprovalResult(ok: Boolean) {
        resultEvents += ok
    }
}

private class FakeSocket : AgentSocketing {
    override var onEvent: ((SocketEvent) -> Unit)? = null
    var openCount = 0
    var failSends = false
    val sentMessages = mutableListOf<ClientMessage>()
    val sentAudio = mutableListOf<ByteArray>()

    override fun open(server: ServerConfiguration) {
        openCount += 1
    }

    override fun send(message: ClientMessage): Boolean {
        if (failSends) return false
        sentMessages += message
        return true
    }

    override fun sendAudio(frame: ByteArray): Boolean {
        sentAudio += frame
        return true
    }

    override fun close(code: Int) {}
    override fun cancel() {}

    fun emit(event: SocketEvent) {
        onEvent?.invoke(event)
    }
}

private class FakeAudioEngine : AudioEngining {
    override var onUplinkFrame: ((ByteArray) -> Unit)? = null
    override var onFailure: (() -> Unit)? = null
    override var isRunning: Boolean = false
    override var isMuted: Boolean = false
    var enqueuedFrames = 0
    var clearCount = 0
    var beginTurnCount = 0
    var endTurnCount = 0

    override fun start(): Boolean {
        isRunning = true
        return true
    }

    override fun stop() {
        isRunning = false
    }

    override fun enqueueDownlinkPcm(pcm24kMono: ByteArray) {
        enqueuedFrames += 1
    }

    override fun enqueueWavClip(wavBytes: ByteArray): Boolean = true

    override fun clearPlayback() {
        clearCount += 1
    }

    override fun beginAgentTurn() {
        beginTurnCount += 1
    }

    override fun endAgentTurn() {
        endTurnCount += 1
    }
}

private class FakeApi : WatchTalkApiClient {
    var complicationsSnapshot = ComplicationsSnapshot(
        clusterShield = "green",
        pendingApprovals = 0,
        nextCommitment = "All clear",
        shortText = "OK",
        updatedAt = "2026-12-27T13:55:00Z",
    )
    var complicationsError: Exception? = null
    var complicationsCalls = 0

    override suspend fun complications(server: ServerConfiguration): ComplicationsSnapshot {
        complicationsCalls += 1
        complicationsError?.let { throw it }
        return complicationsSnapshot
    }

    override suspend fun voices(server: ServerConfiguration): VoiceList =
        VoiceList(emptyList(), null, false)

    override suspend fun voiceSample(voiceId: String, server: ServerConfiguration): ByteArray =
        ByteArray(0)

    override suspend fun acknowledgment(
        voiceId: String,
        etag: String?,
        server: ServerConfiguration
    ): AcknowledgmentDownload = AcknowledgmentDownload.Unchanged

    override suspend fun opening(
        source: OpeningSource,
        voiceId: String,
        server: ServerConfiguration
    ): OpeningDownload = OpeningDownload.Preparing

    override suspend fun waitingVoicemails(server: ServerConfiguration): List<Voicemail> =
        emptyList()

    override suspend fun voicemailAudio(voicemailId: String, server: ServerConfiguration): ByteArray =
        ByteArray(0)

    override suspend fun deleteVoicemail(voicemailId: String, server: ServerConfiguration) {}
    override suspend fun reportMissedCall(callId: String, server: ServerConfiguration) {}
    override suspend fun redeemPairing(
        gatewayHostOrUrl: String,
        code: String,
        deviceModel: String,
    ): PairingRedeemResponse = PairingRedeemResponse(
        userId = "tester",
        token = "test-token",
        tailnetUrl = "wss://agent.example.com/ws",
    )
}
