package com.example.brain

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.brain.core.auth.AuthorizationEngine
import com.example.brain.core.auth.KeystoreSecretManager
import com.example.brain.core.event.BrainEventBus
import com.example.brain.core.model.BindMode
import com.example.brain.core.model.ServerConfig
import com.example.brain.intelligence.HybridRetrievalEngine
import com.example.brain.intelligence.LocalNgramEmbeddingProvider
import com.example.brain.intelligence.MemoryIntelligenceEngine
import com.example.brain.protocol.McpJsonRpcHandler
import com.example.brain.protocol.McpStreamableHttpServer
import com.example.brain.protocol.RestApiHandler
import com.example.brain.storage.AttachmentBlobStore
import com.example.brain.storage.BrainDatabase
import com.example.brain.storage.BrainRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File

private val Context.brainSettingsDataStore by preferencesDataStore(name = "brain_server_settings")

class SettingsStore(
    private val context: Context,
    private val keystore: KeystoreSecretManager
) {
    private val keyPort = intPreferencesKey("server_port")
    private val keyBindMode = stringPreferencesKey("bind_mode")
    private val keyMcpEnabled = booleanPreferencesKey("mcp_enabled")
    private val keyRestEnabled = booleanPreferencesKey("rest_api_enabled")
    private val keyProxyUrl = stringPreferencesKey("public_proxy_url")
    private val keyRateLimit = intPreferencesKey("default_rate_limit")
    private val keyDenyDefault = booleanPreferencesKey("deny_by_default")

    val configFlow: Flow<ServerConfig> = context.brainSettingsDataStore.data.map { prefs: Preferences ->
        ServerConfig(
            port = prefs[keyPort] ?: 8765,
            bindMode = prefs[keyBindMode]?.let { runCatching { BindMode.valueOf(it) }.getOrNull() } ?: BindMode.LAN,
            mcpEnabled = prefs[keyMcpEnabled] ?: true,
            restApiEnabled = prefs[keyRestEnabled] ?: true,
            publicProxyBaseUrl = prefs[keyProxyUrl].orEmpty(),
            denyByDefaultEnforced = prefs[keyDenyDefault] ?: true,
            keystoreActive = keystore.isHardwareKeystoreAvailable(),
            defaultRateLimitPerMinute = prefs[keyRateLimit] ?: 60
        )
    }

    suspend fun updateConfig(config: ServerConfig) {
        context.brainSettingsDataStore.edit { prefs ->
            prefs[keyPort] = config.port.coerceIn(1024, 65535)
            prefs[keyBindMode] = config.bindMode.name
            prefs[keyMcpEnabled] = config.mcpEnabled
            prefs[keyRestEnabled] = config.restApiEnabled
            prefs[keyProxyUrl] = config.publicProxyBaseUrl.trim()
            prefs[keyRateLimit] = config.defaultRateLimitPerMinute.coerceIn(5, 1000)
            prefs[keyDenyDefault] = true // Mandatory security invariant: always deny by default
        }
    }
}

class BrainContainer(val appContext: Context) {
    val keystore = KeystoreSecretManager()
    val eventBus = BrainEventBus()
    val authEngine = AuthorizationEngine()
    val embeddingProvider = LocalNgramEmbeddingProvider()
    val intelligence = MemoryIntelligenceEngine(embeddingProvider)
    val retrieval = HybridRetrievalEngine(embeddingProvider)
    val database = BrainDatabase.getInstance(appContext)
    val attachmentBlobStore = AttachmentBlobStore(File(appContext.filesDir, "brain_blobs"))
    val repository = BrainRepository(database, embeddingProvider, intelligence, retrieval, attachmentBlobStore)
    val jsonRpcHandler = McpJsonRpcHandler(repository, authEngine, eventBus)
    val restApiHandler = RestApiHandler(repository, authEngine, eventBus)
    val mcpServer = McpStreamableHttpServer(jsonRpcHandler, eventBus, restApiHandler)
    val settingsStore = SettingsStore(appContext, keystore)
}

class BrainApplication : Application() {
    lateinit var container: BrainContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = BrainContainer(this)
    }
}
