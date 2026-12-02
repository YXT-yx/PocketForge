package com.pocketforge.core.common

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore AES-256-GCM Secret Vault.
 * Safely persists commercial API keys, GitHub PATs, and signing credentials on-device.
 */
class SecureVault(context: Context?) {

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "pocketforge_commercial_master_aes256"
        private const val PREFS_NAME = "pocketforge_secure_vault"
        private const val GCM_TAG_BITS = 128

        const val KEY_OPENCODE_GO_API = "opencode_go_api_key"
        const val KEY_OPENAI_API = "openai_api_key"
        const val KEY_OPENAI_BASE_URL = "openai_base_url"
        const val KEY_OPENAI_MODEL = "openai_model_id"
        const val KEY_ANTHROPIC_API = "anthropic_api_key"
        const val KEY_GEMINI_API = "gemini_api_key"
        const val KEY_GITHUB_PAT = "github_personal_token"
        const val KEY_TAVILY_SEARCH = "tavily_search_api_key"
        const val KEY_BRAVE_SEARCH = "brave_search_api_key"
        const val KEY_ACTIVE_PROFILE_ID = "active_model_profile_id"
        const val KEY_UI_SCALE_FACTOR = "ui_density_scale_factor"
        const val KEY_THEME_MODE = "muse_ui_theme_mode"
        const val KEY_PINNED_SPACES = "muse_pinned_spaces_v1"
        const val KEY_GUARDRAIL_CONFIG = "loop_guardrail_config_v1"
        const val KEY_CONTEXT_CONFIG = "context_compaction_config_v1"
        const val KEY_SHIZUKU_AUTO_AUTH = "shizuku_auto_auth_enabled"
        const val KEY_MCP_SERVERS_JSON = "mcp_external_servers_v1"
        const val KEY_STORE_FEED_URLS_JSON = "extension_store_feed_urls_v1"
        const val KEY_HITL_POLICIES_JSON = "hitl_policy_rules_v1"
        const val KEY_EMBEDDING_API_KEY = "embedding_provider_api_key"
        const val KEY_EMBEDDING_BASE_URL = "embedding_provider_base_url"
        const val KEY_EMBEDDING_MODEL = "embedding_provider_model_id"
        const val KEY_REMOTE_HUB_URL = "remote_device_hub_ws_url"
        const val KEY_REMOTE_HUB_TOKEN = "remote_device_hub_token"
    }

    private val prefs: SharedPreferences? = context?.applicationContext
        ?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val memoryFallback = mutableMapOf<String, String>()

    private val _configuredKeysFlow = MutableStateFlow<Set<String>>(emptySet())
    val configuredKeysFlow: StateFlow<Set<String>> = _configuredKeysFlow.asStateFlow()

    init {
        refreshConfiguredSet()
    }

    fun putSecret(key: String, plainText: String) {
        val trimmed = plainText.trim()
        if (prefs == null) {
            if (trimmed.isEmpty()) memoryFallback.remove(key) else memoryFallback[key] = trimmed
            refreshConfiguredSet()
            return
        }
        if (trimmed.isEmpty()) {
            prefs.edit().remove(key).apply()
            refreshConfiguredSet()
            return
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
            val payload = Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
            prefs.edit().putString(key, payload).apply()
        } catch (_: Throwable) {
            memoryFallback[key] = trimmed
        }
        refreshConfiguredSet()
    }

    fun getSecret(key: String): String? {
        if (prefs == null) return memoryFallback[key]
        val raw = prefs.getString(key, null) ?: return memoryFallback[key]
        val parts = raw.split(":", limit = 2)
        if (parts.size != 2) return null
        return try {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val cipherBytes = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        } catch (_: Throwable) {
            memoryFallback[key]
        }
    }

    fun hasSecret(key: String): Boolean = !getSecret(key).isNullOrBlank()

    private fun refreshConfiguredSet() {
        val allKeys = listOf(
            KEY_OPENCODE_GO_API,
            KEY_OPENAI_API,
            KEY_ANTHROPIC_API,
            KEY_GEMINI_API,
            KEY_GITHUB_PAT,
            KEY_TAVILY_SEARCH,
            KEY_BRAVE_SEARCH
        )
        _configuredKeysFlow.value = allKeys.filter { hasSecret(it) }.toSet()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(MASTER_KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }
}
