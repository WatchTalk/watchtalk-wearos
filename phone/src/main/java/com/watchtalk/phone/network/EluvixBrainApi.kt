package com.watchtalk.phone.network

import com.watchtalk.phone.protocol.ComplicationsSnapshot
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class BrainProfile(
    val tenantId: String,
    val displayName: String,
    val rolePreset: String,
    val dailyCloudQuotaUsd: Double,
    val hasPasskey: Boolean,
    val enabledScopes: List<String>,
)

data class BrainApproval(
    val id: String,
    val kind: String,
    val title: String,
    val status: String,
    val expiresAt: String? = null,
)

data class BrainWorkOrder(
    val id: String,
    val title: String,
    val status: String,
)

data class IssuedWatchPairCode(
    val code: String,
    val expiresAt: String,
    val tailnetUrl: String?,
    val tunnelUrl: String?,
)

sealed interface BrainChatEvent {
    data class Token(val text: String) : BrainChatEvent
    data class Route(val model: String, val local: Boolean) : BrainChatEvent
    data class Error(val message: String) : BrainChatEvent
    data object Done : BrainChatEvent
}

class EluvixBrainApi(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun getMe(baseUrl: String, token: String): BrainProfile = withContext(Dispatchers.IO) {
        val obj = getJson(baseUrl, "/api/v1/me", token)
        BrainProfile(
            tenantId = obj["tenantId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            displayName = obj["displayName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            rolePreset = obj["rolePreset"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            dailyCloudQuotaUsd = obj["dailyCloudQuotaUsd"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            hasPasskey = obj["hasPasskey"]?.jsonPrimitive?.booleanOrNull ?: false,
            enabledScopes = obj["enabledScopes"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
        )
    }

    suspend fun getBriefingSummary(baseUrl: String, token: String): String = withContext(Dispatchers.IO) {
        getJson(baseUrl, "/api/v1/briefing?peek=true", token)["summary"]?.jsonPrimitive?.contentOrNull ?: "Nominal"
    }

    suspend fun getComplications(baseUrl: String, token: String): ComplicationsSnapshot = withContext(Dispatchers.IO) {
        val obj = getJson(baseUrl, "/api/v1/watch/complications", token)
        ComplicationsSnapshot(
            clusterShield = obj["clusterShield"]?.jsonPrimitive?.contentOrNull ?: "green",
            pendingApprovals = obj["pendingApprovals"]?.jsonPrimitive?.intOrNull ?: 0,
            nextCommitment = obj["nextCommitment"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            shortText = obj["shortText"]?.jsonPrimitive?.contentOrNull ?: "OK",
            updatedAt = obj["updatedAt"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            tenantId = obj["tenantId"]?.jsonPrimitive?.contentOrNull,
        )
    }

    suspend fun listPendingApprovals(baseUrl: String, token: String): List<BrainApproval> = withContext(Dispatchers.IO) {
        val obj = getJson(baseUrl, "/api/v1/approvals?status=pending", token)
        obj["approvals"]?.jsonArray?.mapNotNull { el ->
            val a = el as? JsonObject ?: return@mapNotNull null
            BrainApproval(
                id = a["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                kind = a["kind"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                title = a["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                status = a["status"]?.jsonPrimitive?.contentOrNull ?: "pending",
                expiresAt = a["expiresAt"]?.jsonPrimitive?.contentOrNull,
            )
        }.orEmpty()
    }

    suspend fun redeemAuthCode(baseUrl: String, code: String): String = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trimEnd('/')
        val body = buildJsonObject { put("code", code.trim()) }.toString()
        val req = Request.Builder()
            .url("$cleanBase/api/v1/auth/mobile/redeem")
            .post(body.toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw IOException("Auth code redeem failed (${res.code}): ${raw.take(180)}")
            }
            val obj = json.parseToJsonElement(raw).jsonObject
            obj["token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: throw IOException("Missing token in auth code redeem response")
        }
    }

    suspend fun decideApproval(baseUrl: String, token: String, id: String, decision: String) = withContext(Dispatchers.IO) {
        val encodedId = URLEncoder.encode(id, "UTF-8")
        val body = buildJsonObject { put("decision", decision) }.toString()
        postJson(baseUrl, "/api/v1/approvals/$encodedId/decide", token, body)
    }

    suspend fun listWorkOrders(baseUrl: String, token: String): List<BrainWorkOrder> = withContext(Dispatchers.IO) {
        val obj = getJson(baseUrl, "/api/v1/work-orders", token)
        obj["workOrders"]?.jsonArray?.mapNotNull { el ->
            val w = el as? JsonObject ?: return@mapNotNull null
            BrainWorkOrder(
                id = w["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                title = w["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                status = w["status"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }.orEmpty()
    }

    suspend fun issueWatchPairingCode(
        baseUrl: String,
        token: String,
        deviceLabel: String = "Pixel Watch 2",
        ttlSeconds: Int = 90,
    ): IssuedWatchPairCode = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("deviceLabel", deviceLabel)
            put("ttlSeconds", ttlSeconds)
        }.toString()
        val obj = postJson(baseUrl, "/api/v1/auth/pair/issue", token, payload)
        IssuedWatchPairCode(
            code = obj["code"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            expiresAt = obj["expiresAt"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            tailnetUrl = obj["tailnetUrl"]?.jsonPrimitive?.contentOrNull,
            tunnelUrl = obj["tunnelUrl"]?.jsonPrimitive?.contentOrNull,
        )
    }

    fun streamChat(
        baseUrl: String,
        token: String,
        message: String,
        scope: String,
    ): Flow<BrainChatEvent> = flow {
        val url = "${baseUrl.trimEnd('/')}/api/v1/chat"
        val body = buildJsonObject {
            put("message", message)
            put("scope", scope)
        }.toString().toRequestBody(jsonMedia)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "text/event-stream")
            .post(body)
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                emit(BrainChatEvent.Error("HTTP ${res.code}"))
                return@use
            }
            val source = res.body?.source() ?: return@use
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data: ")) continue
                val obj = runCatching { json.parseToJsonElement(line.removePrefix("data: ")).jsonObject }.getOrNull() ?: continue
                when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                    "token" -> emit(BrainChatEvent.Token(obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()))
                    "route" -> emit(
                        BrainChatEvent.Route(
                            model = obj["model"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            local = obj["local"]?.jsonPrimitive?.booleanOrNull ?: false,
                        )
                    )
                    "stop_and_ask" -> emit(
                        BrainChatEvent.Token(
                            obj["stopAndAsk"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty()
                        )
                    )
                    "error" -> emit(BrainChatEvent.Error(obj["message"]?.jsonPrimitive?.contentOrNull ?: "error"))
                    "done" -> emit(BrainChatEvent.Done)
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun getJson(baseUrl: String, path: String, token: String): JsonObject {
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}$path")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw IOException(extractError(raw, res.code))
            }
            return json.parseToJsonElement(raw).jsonObject
        }
    }

    private fun postJson(baseUrl: String, path: String, token: String, payload: String): JsonObject {
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}$path")
            .header("Authorization", "Bearer $token")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw IOException(extractError(raw, res.code))
            }
            return if (raw.isBlank()) buildJsonObject {} else json.parseToJsonElement(raw).jsonObject
        }
    }

    private fun extractError(raw: String, code: Int): String = runCatching {
        val obj = json.parseToJsonElement(raw).jsonObject
        obj["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull ?: "HTTP $code"
    }.getOrDefault("HTTP $code")
}
