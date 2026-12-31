package com.watchtalk.phone

import com.watchtalk.phone.network.EluvixBrainApi
import com.watchtalk.phone.network.PhoneWatchTalkRestClient
import com.watchtalk.phone.protocol.EluvixDeepLink
import com.watchtalk.phone.protocol.PhoneClientMessages
import com.watchtalk.phone.protocol.PhoneServerMessage
import com.watchtalk.phone.protocol.PhoneWireProtocol
import com.watchtalk.wear.audio.PhoneOpusDecoder
import com.watchtalk.wear.audio.PhoneOpusEncoder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneClientAndPairingTest {

    @Test
    fun deepLinksParseFragmentsAndRedactSecrets() {
        val authCode = PhoneWireProtocol.parseDeepLink(
            "eluvix://auth?brain=https%3A%2F%2Fbrain.eluvix.com&watch=watch.eluvix.com#code=once_60s_xyz"
        ) as EluvixDeepLink.Auth
        assertEquals("https://brain.eluvix.com", authCode.brainUrl)
        assertEquals("watch.eluvix.com", authCode.watchHost)
        assertEquals("once_60s_xyz", authCode.code)
        assertFalse(authCode.toString().contains("once_60s_xyz"))

        val auth = PhoneWireProtocol.parseDeepLink(
            "eluvix://auth?brain=https%3A%2F%2Fbrain.eluvix.com&watch=watch.eluvix.com#token=elx_brain_secret_123"
        ) as EluvixDeepLink.Auth
        assertEquals("https://brain.eluvix.com", auth.brainUrl)
        assertEquals("watch.eluvix.com", auth.watchHost)
        assertEquals("elx_brain_secret_123", auth.token)
        assertFalse(auth.toString().contains("elx_brain_secret_123"))

        val pair = PhoneWireProtocol.parseDeepLink(
            "eluvix://pair-watch?host=watch.eluvix.com#code=ab3-x9k"
        ) as EluvixDeepLink.PairWatch
        assertEquals("watch.eluvix.com", pair.watchHost)
        assertEquals("AB3X9K", pair.code)
        assertFalse(pair.toString().contains("AB3X9K"))

        assertEquals(EluvixDeepLink.StartCall, PhoneWireProtocol.parseDeepLink("eluvix://call"))
        assertEquals(
            "watchtalk://pair?host=watch.eluvix.com&code=AB3X9K",
            PhoneWireProtocol.buildWatchPairUriString("wss://watch.eluvix.com/ws", "ab3-x9k"),
        )
    }

    @Test
    fun neverVoiceKindsRequirePasskey() {
        assertTrue(PhoneWireProtocol.isPasskeyRequired("firewall-rule"))
        assertTrue(PhoneWireProtocol.isPasskeyRequired("email-send-external"))
        assertFalse(PhoneWireProtocol.isPasskeyRequired("delegate-work"))
    }

    @Test
    fun wireMessagesEncodeAndroidPlatformAndDecodeReady() {
        val startJson = PhoneClientMessages.sessionStart(
            deviceModel = "Google Pixel 7a",
            osVersion = "17",
            appVersion = "0.3.0",
            voice = "af_heart",
            tier = "eluvix/fast-local",
            acknowledged = true,
        )
        assertTrue(startJson.contains("\"platform\":\"android\""))
        assertTrue(startJson.contains("\"audio_codecs\":[\"opus\"]"))

        val ready = PhoneServerMessage.decode(
            """{"type":"session.ready","session_id":"s1","audio":{"uplink":{"encoding":"opus","sample_rate":16000},"downlink":{"encoding":"opus","sample_rate":24000}},"voice":"af_heart","voices":[{"id":"af_heart","name":"Heart"}]}"""
        ) as PhoneServerMessage.SessionReady
        assertEquals("s1", ready.sessionId)
        assertEquals("af_heart", ready.voices?.current)
    }

    @Test
    fun brainApiAndWatchPairRedeemRoundTrip() {
        val server = MockWebServer()
        server.start()
        try {
            val base = "http://localhost:${server.port}"
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"tenantId":"josh","displayName":"Josh","rolePreset":"operator-admin","dailyCloudQuotaUsd":15.0,"hasPasskey":true,"enabledScopes":["personal","cluster"]}"""
                )
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"code":"AB3X9K","expiresAt":"2026-12-28T08:00:00Z","tailnetUrl":"wss://watch.eluvix.com/ws","tunnelUrl":"wss://watch.eluvix.com/ws"}"""
                )
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"user_id":"josh","display_name":"Josh","device_id":"phone-1","token":"elx_brain_josh_phone_abc"}"""
                )
            )

            val brain = EluvixBrainApi()
            server.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"token":"elx_exchanged_tok"}""")
            )
            val me = runBlocking { brain.getMe(base, "tap-tok") }
            assertEquals("josh", me.tenantId)
            assertTrue(me.hasPasskey)

            val issued = runBlocking { brain.issueWatchPairingCode(base, "tap-tok", "Pixel Watch 2") }
            assertEquals("AB3X9K", issued.code)

            val watchRest = PhoneWatchTalkRestClient()
            val redeemed = runBlocking { watchRest.redeemPairing(base, issued.code, "Pixel 7a") }
            assertEquals("josh", redeemed.userId)
            assertFalse(redeemed.toString().contains("elx_brain_josh_phone_abc"))

            val exchanged = runBlocking { brain.redeemAuthCode(base, "once_60s_xyz") }
            assertEquals("elx_exchanged_tok", exchanged)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun phoneOpusRoundTrips20MsFrames() {
        val encoder = PhoneOpusEncoder(16_000)
        val decoder = PhoneOpusDecoder(24_000)
        val pcm = ByteArray(640)
        for (i in 0 until 320) {
            val s = (sin(2.0 * PI * 440.0 * i / 16_000.0) * 10_000).toInt()
            pcm[i * 2] = (s and 0xFF).toByte()
            pcm[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
        }
        val packets = encoder.encode(pcm)
        assertEquals(1, packets.size)
        val decoded = decoder.decode(packets.first())
        assertNotNull(decoded)
        assertEquals(960, decoded!!.size)
        encoder.close()
        decoder.close()
    }
}
