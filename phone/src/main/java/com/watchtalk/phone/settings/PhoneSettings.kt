package com.watchtalk.phone.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.watchtalk.phone.protocol.PhoneWireProtocol
import com.watchtalk.phone.protocol.VoiceCatalog
import com.watchtalk.phone.protocol.VoiceOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class PhoneSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("eluvix_phone_prefs", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _brainUrl = MutableStateFlow(prefs.getString(KEY_BRAIN_URL, DEFAULT_BRAIN_URL).orEmpty().ifBlank { DEFAULT_BRAIN_URL })
    val brainUrl: StateFlow<String> = _brainUrl.asStateFlow()

    private val _brainToken = MutableStateFlow(readSecret(KEY_BRAIN_TOKEN))
    val brainToken: StateFlow<String> = _brainToken.asStateFlow()

    private val _watchGatewayHost = MutableStateFlow(
        prefs.getString(KEY_WATCH_HOST, DEFAULT_WATCH_HOST).orEmpty().ifBlank { DEFAULT_WATCH_HOST }
    )
    val watchGatewayHost: StateFlow<String> = _watchGatewayHost.asStateFlow()

    private val _watchVoiceToken = MutableStateFlow(readSecret(KEY_WATCH_TOKEN))
    val watchVoiceToken: StateFlow<String> = _watchVoiceToken.asStateFlow()

    private val _tenantId = MutableStateFlow(prefs.getString(KEY_TENANT_ID, "").orEmpty())
    val tenantId: StateFlow<String> = _tenantId.asStateFlow()

    private val _selectedVoiceId = MutableStateFlow(prefs.getString(KEY_VOICE_ID, null))
    val selectedVoiceId: StateFlow<String?> = _selectedVoiceId.asStateFlow()

    private val _selectedTier = MutableStateFlow(prefs.getString(KEY_TIER, null))
    val selectedTier: StateFlow<String?> = _selectedTier.asStateFlow()

    private val _catalog = MutableStateFlow(loadCatalog())
    val catalog: StateFlow<VoiceCatalog?> = _catalog.asStateFlow()

    fun saveBrainAuth(url: String?, token: String?) {
        val cleanUrl = url?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: _brainUrl.value
        _brainUrl.value = cleanUrl
        prefs.edit().putString(KEY_BRAIN_URL, cleanUrl).apply()
        if (token != null) {
            val cleanTok = token.trim()
            _brainToken.value = cleanTok
            writeSecret(KEY_BRAIN_TOKEN, cleanTok)
        }
    }

    fun saveWatchGatewayHost(rawHost: String) {
        val clean = PhoneWireProtocol.normalizeGatewayHost(rawHost).ifBlank { DEFAULT_WATCH_HOST }
        _watchGatewayHost.value = clean
        prefs.edit().putString(KEY_WATCH_HOST, clean).apply()
    }

    fun saveWatchVoiceToken(token: String) {
        val clean = token.trim()
        _watchVoiceToken.value = clean
        writeSecret(KEY_WATCH_TOKEN, clean)
    }

    fun saveTenantId(id: String) {
        val clean = id.trim()
        _tenantId.value = clean
        prefs.edit().putString(KEY_TENANT_ID, clean).apply()
    }

    fun selectVoice(voiceId: String?) {
        val clean = voiceId?.trim()?.ifEmpty { null }
        _selectedVoiceId.value = clean
        prefs.edit().apply {
            if (clean == null) remove(KEY_VOICE_ID) else putString(KEY_VOICE_ID, clean)
        }.apply()
    }

    fun selectTier(tier: String?) {
        val clean = tier?.trim()?.ifEmpty { null }
        _selectedTier.value = clean
        prefs.edit().apply {
            if (clean == null) remove(KEY_TIER) else putString(KEY_TIER, clean)
        }.apply()
    }

    fun updateCatalog(newCatalog: VoiceCatalog?) {
        if (_catalog.value == newCatalog) return
        _catalog.value = newCatalog
        prefs.edit().apply {
            if (newCatalog == null) {
                remove(KEY_CATALOG_VOICES)
                remove(KEY_CATALOG_CURRENT)
            } else {
                putString(KEY_CATALOG_VOICES, json.encodeToString(newCatalog.voices))
                putString(KEY_CATALOG_CURRENT, newCatalog.current)
            }
        }.apply()
    }

    fun effectiveVoiceId(): String? = _selectedVoiceId.value ?: _catalog.value?.current

    fun clearAllAuth() {
        _brainToken.value = ""
        _watchVoiceToken.value = ""
        _tenantId.value = ""
        writeSecret(KEY_BRAIN_TOKEN, "")
        writeSecret(KEY_WATCH_TOKEN, "")
        prefs.edit().remove(KEY_TENANT_ID).apply()
    }

    private fun loadCatalog(): VoiceCatalog? {
        val raw = prefs.getString(KEY_CATALOG_VOICES, null) ?: return null
        val cur = prefs.getString(KEY_CATALOG_CURRENT, null) ?: return null
        return runCatching {
            val list = json.decodeFromString<List<VoiceOption>>(raw)
            if (list.isNotEmpty()) VoiceCatalog(list, cur) else null
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            KEYSTORE_PROVIDER,
        ).apply {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
        }.generateKey()
    }.getOrNull()

    private fun writeSecret(key: String, value: String) {
        if (value.isEmpty()) {
            prefs.edit().remove(key).apply()
            return
        }
        val secretKey = getOrCreateKey() ?: return
        runCatching {
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val ct = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + ct.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(ct, 0, combined, 1 + iv.size, ct.size)
            prefs.edit().putString(key, Base64.encodeToString(combined, Base64.NO_WRAP)).apply()
        }
    }

    private fun readSecret(key: String): String {
        val raw = prefs.getString(key, null) ?: return ""
        val secretKey = getOrCreateKey() ?: return ""
        return runCatching {
            val combined = Base64.decode(raw, Base64.NO_WRAP)
            val ivLen = combined[0].toInt() and 0xFF
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ct = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrDefault("")
    }

    companion object {
        const val DEFAULT_BRAIN_URL = "https://brain.eluvix.com"
        const val DEFAULT_WATCH_HOST = "watch.eluvix.com"

        val DEFAULT_TIERS = listOf(
            "auto",
            "eluvix/fast-local",
            "eluvix/code-specialist",
            "eluvix/heavy-reasoning",
            "eluvix/frontier-verified",
        )

        fun tierLabel(tier: String): String = when (tier) {
            "auto" -> "Auto ($0 Local)"
            "eluvix/fast-local" -> "Fast Local"
            "eluvix/code-specialist" -> "Code Specialist"
            "eluvix/heavy-reasoning" -> "Heavy Reasoning"
            "eluvix/frontier-verified" -> "Frontier Verified"
            else -> tier
        }

        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "eluvix_phone_secrets_v1"
        private const val AES_GCM = "AES/GCM/NoPadding"
        private const val KEY_BRAIN_URL = "brain.url"
        private const val KEY_BRAIN_TOKEN = "brain.token.enc"
        private const val KEY_WATCH_HOST = "watch.host"
        private const val KEY_WATCH_TOKEN = "watch.token.enc"
        private const val KEY_TENANT_ID = "tenant.id"
        private const val KEY_VOICE_ID = "voice.id"
        private const val KEY_TIER = "eluvix.tier"
        private const val KEY_CATALOG_VOICES = "voice.catalog"
        private const val KEY_CATALOG_CURRENT = "voice.catalog.current"
    }
}
