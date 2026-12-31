package com.watchtalk.phone.protocol

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

object PhoneWireProtocol {
    const val VERSION = 1
    const val MAX_TEXT_BYTE_COUNT = 16_384
    const val UPLINK_SAMPLE_RATE = 16_000
    const val DOWNLINK_SAMPLE_RATE = 24_000
    const val FRAME_MS = 20
    const val UPLINK_FRAME_BYTES = UPLINK_SAMPLE_RATE * 2 * FRAME_MS / 1000 // 640
    const val DOWNLINK_FRAME_BYTES = DOWNLINK_SAMPLE_RATE * 2 * FRAME_MS / 1000 // 960
    const val CODEC_OPUS = "opus"

    val NEVER_VOICE_KINDS = setOf(
        "firewall-rule",
        "email-send-external",
        "secret-rotate",
        "deploy-production",
        "dns-update",
        "billing-charge",
        "tenant-delete",
    )

    fun isPasskeyRequired(kind: String): Boolean =
        kind.trim().lowercase() in NEVER_VOICE_KINDS

    fun buildWatchPairUriString(watchHost: String, code: String): String {
        val cleanHost = normalizeGatewayHost(watchHost).ifBlank { "watch.eluvix.com" }
        val cleanCode = normalizePairingCode(code)
        val encHost = URLEncoder.encode(cleanHost, "UTF-8")
        val encCode = URLEncoder.encode(cleanCode, "UTF-8")
        return "watchtalk://pair?host=$encHost&code=$encCode"
    }

    fun normalizeGatewayHost(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            val candidate = if ("://" in trimmed) trimmed else "https://$trimmed"
            URI(candidate).let { u ->
                val host = u.host ?: return trimmed.removePrefix("https://").removePrefix("http://")
                    .removePrefix("wss://").removePrefix("ws://").substringBefore("/")
                if (u.port > 0) "$host:${u.port}" else host
            }
        } catch (_: Exception) {
            trimmed.removePrefix("https://").removePrefix("http://")
                .removePrefix("wss://").removePrefix("ws://").substringBefore("/")
        }
    }

    fun normalizePairingCode(raw: String): String =
        raw.trim().uppercase().replace(" ", "").replace("-", "").filter { it.isLetterOrDigit() }

    fun formatPairingCode(raw: String): String {
        val clean = normalizePairingCode(raw)
        return if (clean.length == 6) "${clean.take(3)}-${clean.drop(3)}" else clean
    }

    fun buildWsUrl(gatewayHostOrUrl: String): String {
        val raw = gatewayHostOrUrl.trim()
        if (raw.startsWith("wss://") || raw.startsWith("ws://")) return raw
        val host = normalizeGatewayHost(raw).ifBlank { "watch.eluvix.com" }
        val scheme = if (isLoopbackHost(host)) "ws" else "wss"
        return "$scheme://$host/ws"
    }

    fun buildHttpBase(gatewayHostOrUrl: String): String {
        val raw = gatewayHostOrUrl.trim().trimEnd('/')
        if (raw.startsWith("https://") || raw.startsWith("http://")) {
            return raw.removeSuffix("/ws")
        }
        val host = normalizeGatewayHost(raw).ifBlank { "watch.eluvix.com" }
        val scheme = if (isLoopbackHost(host)) "http" else "https"
        return "$scheme://$host"
    }

    fun isLoopbackHost(hostWithPort: String): Boolean {
        val host = hostWithPort.substringBefore(":").lowercase()
        return host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2"
    }

    /**
     * Parses `eluvix://` deep links without exposing tokens or codes via `toString()`.
     */
    fun parseDeepLink(rawUri: String): EluvixDeepLink? {
        val uri = runCatching { URI(rawUri) }.getOrNull() ?: return null
        if (!uri.scheme.equals("eluvix", ignoreCase = true)) return null
        val query = parseKv(uri.rawQuery)
        val fragment = parseKv(uri.rawFragment)
        return when (uri.host?.lowercase()) {
            "auth" -> {
                val code = (fragment["code"] ?: query["code"])?.trim().orEmpty()
                val legacyToken = if (code.isEmpty()) (fragment["token"] ?: query["token"])?.trim().orEmpty() else ""
                if (code.isEmpty() && legacyToken.isEmpty()) return null
                EluvixDeepLink.Auth(
                    brainUrl = query["brain"]?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() },
                    watchHost = query["watch"]?.trim()?.let(::normalizeGatewayHost)?.takeIf { it.isNotEmpty() },
                    code = code.takeIf { it.isNotEmpty() },
                    token = legacyToken.takeIf { it.isNotEmpty() },
                )
            }
            "pair-watch" -> {
                val code = normalizePairingCode(fragment["code"] ?: query["code"].orEmpty())
                if (code.isEmpty()) return null
                EluvixDeepLink.PairWatch(
                    watchHost = query["host"]?.trim()?.let(::normalizeGatewayHost)?.takeIf { it.isNotEmpty() },
                    code = code,
                )
            }
            "call" -> EluvixDeepLink.StartCall
            "approved" -> EluvixDeepLink.Approved(query["id"]?.trim())
            else -> null
        }
    }

    private fun parseKv(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in raw.split('&')) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            val k = runCatching { URLDecoder.decode(part.substring(0, idx), "UTF-8") }.getOrNull() ?: continue
            val v = runCatching { URLDecoder.decode(part.substring(idx + 1), "UTF-8") }.getOrNull() ?: continue
            out[k] = v
        }
        return out
    }
}

sealed interface EluvixDeepLink {
    data class Auth(
        val brainUrl: String?,
        val watchHost: String?,
        val code: String? = null,
        val token: String? = null,
    ) : EluvixDeepLink {
        override fun toString(): String =
            "Auth(brainUrl=$brainUrl, watchHost=$watchHost, code=<redacted>, token=<redacted>)"
    }

    data class PairWatch(
        val watchHost: String?,
        val code: String,
    ) : EluvixDeepLink {
        override fun toString(): String = "PairWatch(watchHost=$watchHost, code=<redacted>)"
    }

    data object StartCall : EluvixDeepLink
    data class Approved(val approvalId: String?) : EluvixDeepLink
}

@Serializable
data class VoiceOption(
    val id: String,
    val name: String,
)

@Serializable
data class VoiceCatalog(
    val voices: List<VoiceOption>,
    val current: String,
)

@Serializable
data class PairingRedeemResponse(
    val userId: String,
    val displayName: String? = null,
    val deviceId: String? = null,
    val token: String,
    val tailnetUrl: String? = null,
    val tunnelUrl: String? = null,
) {
    override fun toString(): String = "PairingRedeemResponse(userId=$userId, deviceId=$deviceId, token=<redacted>)"
}

data class ComplicationsSnapshot(
    val clusterShield: String = "green",
    val pendingApprovals: Int = 0,
    val nextCommitment: String = "",
    val shortText: String = "OK",
    val updatedAt: String = "",
    val tenantId: String? = null,
)

data class VoicemailItem(
    val id: String,
    val title: String,
    val createdAt: String? = null,
    val durationSeconds: Double? = null,
)

sealed interface PhoneServerMessage {
    data class SessionReady(
        val sessionId: String,
        val uplinkEncoding: String,
        val uplinkSampleRate: Int,
        val downlinkEncoding: String,
        val downlinkSampleRate: Int,
        val resumeToken: String?,
        val resumed: Boolean,
        val voices: VoiceCatalog?,
    ) : PhoneServerMessage

    data object AgentSpeakingStarted : PhoneServerMessage
    data class AgentSpeakingStopped(val reason: String) : PhoneServerMessage
    data object PlaybackClear : PhoneServerMessage
    data class Transcript(val role: String, val text: String, val isFinal: Boolean) : PhoneServerMessage
    data class AgentRoute(
        val upstream: String,
        val model: String,
        val tier: String,
        val local: Boolean,
        val costUsd: Double,
    ) : PhoneServerMessage

    data class ApprovalStaged(
        val approvalId: String,
        val kind: String,
        val title: String,
        val voiceApprovable: Boolean,
        val expiresAt: String? = null,
    ) : PhoneServerMessage

    data class ApprovalResult(
        val approvalId: String,
        val decision: String,
        val ok: Boolean,
        val status: String = "",
        val message: String = "",
    ) : PhoneServerMessage

    data class ComplicationsUpdate(val snapshot: ComplicationsSnapshot) : PhoneServerMessage
    data class SessionEnd(val reason: String) : PhoneServerMessage
    data class ErrorMessage(val code: String, val fatal: Boolean) : PhoneServerMessage
    data class Unknown(val type: String) : PhoneServerMessage

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(raw: String): PhoneServerMessage? {
            if (raw.toByteArray(Charsets.UTF_8).size > PhoneWireProtocol.MAX_TEXT_BYTE_COUNT) return null
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
            val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return null
            return when (type) {
                "session.ready" -> {
                    val audioObj = obj["audio"]?.jsonObject
                    val up = audioObj?.get("uplink")?.jsonObject
                    val down = audioObj?.get("downlink")?.jsonObject
                    val voicesArr = obj["voices"] as? JsonArray
                    val voiceOptions = voicesArr?.mapNotNull { el ->
                        val vObj = el as? JsonObject ?: return@mapNotNull null
                        val id = vObj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        val name = vObj["name"]?.jsonPrimitive?.contentOrNull ?: id
                        VoiceOption(id = id, name = name)
                    }.orEmpty()
                    val currentVoice = obj["voice"]?.jsonPrimitive?.contentOrNull
                    val catalog = if (voiceOptions.isNotEmpty() && !currentVoice.isNullOrBlank()) {
                        VoiceCatalog(voices = voiceOptions, current = currentVoice)
                    } else null
                    SessionReady(
                        sessionId = obj["session_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        uplinkEncoding = up?.get("encoding")?.jsonPrimitive?.contentOrNull ?: "opus",
                        uplinkSampleRate = up?.get("sample_rate")?.jsonPrimitive?.intOrNull ?: 16_000,
                        downlinkEncoding = down?.get("encoding")?.jsonPrimitive?.contentOrNull ?: "opus",
                        downlinkSampleRate = down?.get("sample_rate")?.jsonPrimitive?.intOrNull ?: 24_000,
                        resumeToken = obj["resume_token"]?.jsonPrimitive?.contentOrNull,
                        resumed = obj["resumed"]?.jsonPrimitive?.booleanOrNull ?: false,
                        voices = catalog,
                    )
                }
                "agent.speaking.started" -> AgentSpeakingStarted
                "agent.speaking.stopped" -> AgentSpeakingStopped(
                    reason = obj["reason"]?.jsonPrimitive?.contentOrNull ?: "done",
                )
                "playback.clear" -> PlaybackClear
                "transcript" -> Transcript(
                    role = obj["role"]?.jsonPrimitive?.contentOrNull ?: "agent",
                    text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    isFinal = obj["final"]?.jsonPrimitive?.booleanOrNull ?: true,
                )
                "agent.route" -> AgentRoute(
                    upstream = obj["upstream"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    model = obj["model"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    tier = obj["tier"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    local = obj["local"]?.jsonPrimitive?.booleanOrNull ?: false,
                    costUsd = obj["cost_usd"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                )
                "approval.staged" -> {
                    val approvalId = obj["approval_id"]?.jsonPrimitive?.contentOrNull ?: return null
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: return null
                    val voiceApprovable = obj["voice_approvable"]?.jsonPrimitive?.booleanOrNull ?: return null
                    ApprovalStaged(
                        approvalId = approvalId,
                        kind = obj["kind"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        title = title,
                        voiceApprovable = voiceApprovable,
                        expiresAt = obj["expires_at"]?.jsonPrimitive?.contentOrNull,
                    )
                }
                "approval.result" -> ApprovalResult(
                    approvalId = obj["approval_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    decision = obj["decision"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false,
                    status = obj["status"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    message = obj["message"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
                "complications.update" -> ComplicationsUpdate(
                    ComplicationsSnapshot(
                        clusterShield = obj["cluster_shield"]?.jsonPrimitive?.contentOrNull ?: "green",
                        pendingApprovals = obj["pending_approvals"]?.jsonPrimitive?.intOrNull ?: 0,
                        nextCommitment = obj["next_commitment"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        shortText = obj["short_text"]?.jsonPrimitive?.contentOrNull ?: "OK",
                        updatedAt = obj["updated_at"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    )
                )
                "session.end" -> SessionEnd(obj["reason"]?.jsonPrimitive?.contentOrNull ?: "normal")
                "error" -> ErrorMessage(
                    code = obj["code"]?.jsonPrimitive?.contentOrNull ?: "error",
                    fatal = obj["fatal"]?.jsonPrimitive?.booleanOrNull ?: false,
                )
                else -> Unknown(type)
            }
        }
    }
}

object PhoneClientMessages {
    fun sessionStart(
        deviceModel: String,
        osVersion: String,
        appVersion: String,
        voice: String?,
        tier: String?,
        acknowledged: Boolean,
        resumeSessionId: String? = null,
        resumeToken: String? = null,
    ): String = buildJsonObject {
        put("type", "session.start")
        put("protocol_version", PhoneWireProtocol.VERSION)
        putJsonObject("audio") {
            putJsonObject("uplink") {
                put("encoding", PhoneWireProtocol.CODEC_OPUS)
                put("sample_rate", PhoneWireProtocol.UPLINK_SAMPLE_RATE)
                put("channels", 1)
                put("frame_duration_ms", PhoneWireProtocol.FRAME_MS)
            }
            putJsonObject("downlink") {
                put("encoding", PhoneWireProtocol.CODEC_OPUS)
                put("sample_rate", PhoneWireProtocol.DOWNLINK_SAMPLE_RATE)
                put("channels", 1)
                put("frame_duration_ms", PhoneWireProtocol.FRAME_MS)
            }
        }
        putJsonObject("client") {
            put("app", "EluvixPhone")
            put("app_version", appVersion)
            put("platform", "android")
            put("os_version", osVersion)
            put("device_model", deviceModel)
        }
        put("transcripts", true)
        if (!resumeSessionId.isNullOrBlank() && !resumeToken.isNullOrBlank()) {
            putJsonObject("resume") {
                put("session_id", resumeSessionId)
                put("token", resumeToken)
            }
        }
        putJsonObject("options") {
            putJsonArray("audio_codecs") {
                add(JsonPrimitive(PhoneWireProtocol.CODEC_OPUS))
            }
            if (!voice.isNullOrBlank()) put("voice", voice)
            if (!tier.isNullOrBlank()) put("tier", tier)
            if (acknowledged) put("acknowledged", true)
        }
    }.toString()

    fun sessionEnd(reason: String = "user_hangup"): String = buildJsonObject {
        put("type", "session.end")
        put("protocol_version", PhoneWireProtocol.VERSION)
        put("reason", reason)
    }.toString()

    fun approvalDecide(approvalId: String, decision: String): String {
        require(decision == "approved" || decision == "rejected")
        return buildJsonObject {
            put("type", "approval.decide")
            put("protocol_version", PhoneWireProtocol.VERSION)
            put("approval_id", approvalId)
            put("decision", decision)
        }.toString()
    }
}

data class DecodedWav(
    val pcmS16LeMono: ByteArray,
    val sampleRate: Int,
) {
    fun resampleTo(targetRate: Int): ByteArray {
        if (sampleRate == targetRate || pcmS16LeMono.isEmpty()) return pcmS16LeMono
        val inSamples = pcmS16LeMono.size / 2
        if (inSamples <= 1) return pcmS16LeMono
        val inBuf = ByteBuffer.wrap(pcmS16LeMono).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val outSamples = ((inSamples.toLong() * targetRate) / sampleRate).toInt().coerceAtLeast(1)
        val outBytes = ByteArray(outSamples * 2)
        val outBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val ratio = sampleRate.toDouble() / targetRate.toDouble()
        for (i in 0 until outSamples) {
            val pos = i * ratio
            val idx = pos.toInt().coerceIn(0, inSamples - 1)
            val next = (idx + 1).coerceAtMost(inSamples - 1)
            val frac = pos - idx
            val s0 = inBuf.get(idx).toInt()
            val s1 = inBuf.get(next).toInt()
            outBuf.put(
                i,
                (s0 + (s1 - s0) * frac).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            )
        }
        return outBytes
    }
}

object PhoneWavParser {
    fun parse(wavBytes: ByteArray): DecodedWav? {
        if (wavBytes.size < 44) return null
        val buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        if (fourCc(wavBytes, 0) != "RIFF" || fourCc(wavBytes, 8) != "WAVE") return null
        var offset = 12
        var format = 0
        var channels = 0
        var sampleRate = 0
        var bits = 0
        var dataOffset = -1
        var dataSize = 0
        while (offset + 8 <= wavBytes.size) {
            val id = fourCc(wavBytes, offset)
            val size = buf.getInt(offset + 4)
            if (size < 0) return null
            val body = offset + 8
            if (id == "fmt " && size >= 16 && body + 16 <= wavBytes.size) {
                format = buf.getShort(body).toInt() and 0xFFFF
                channels = buf.getShort(body + 2).toInt() and 0xFFFF
                sampleRate = buf.getInt(body + 4)
                bits = buf.getShort(body + 14).toInt() and 0xFFFF
            } else if (id == "data") {
                dataOffset = body
                dataSize = size.coerceAtMost(wavBytes.size - body)
                break
            }
            val padded = size + (size and 1)
            if (body + padded < offset) return null
            offset = body + padded
        }
        if (format != 1 || channels < 1 || sampleRate <= 0 || bits != 16 || dataOffset < 0 || dataSize <= 0) {
            return null
        }
        val frameSize = channels * 2
        val frames = dataSize / frameSize
        val mono = if (channels == 1) {
            wavBytes.copyOfRange(dataOffset, dataOffset + frames * 2)
        } else {
            val out = ByteArray(frames * 2)
            val sb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            for (f in 0 until frames) {
                var sum = 0
                for (c in 0 until channels) {
                    sum += buf.getShort(dataOffset + f * frameSize + c * 2).toInt()
                }
                sb.put(f, (sum / channels).toShort())
            }
            out
        }
        return DecodedWav(mono, sampleRate)
    }

    private fun fourCc(bytes: ByteArray, offset: Int): String = String(bytes, offset, 4, Charsets.US_ASCII)
}
