package com.example.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.domain.model.ConnectionType
import com.example.domain.model.RiskConfig
import com.example.domain.model.normalizeSupportedInstrument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persisted non-sensitive connection config + AES-256 Keystore-encrypted bridge/API tokens.
 *
 * Security invariants:
 * - MT5 account passwords are NEVER stored in or transmitted from the Android app.
 * - Live (non-demo) execution is strictly blocked; DEMO_ONLY auto-scan and demo execution arm automatically on startup once verified.
 * - Default broker is "Deriv.com Limited"; server is blank unless explicitly configured.
 */
data class StoredConnectionConfig(
    val connectionType: ConnectionType = ConnectionType.AEGIS_BRIDGE,
    val derivAppId: String = "1089",
    val derivApiToken: String = "",
    val bridgeBaseUrl: String = "",
    val bridgeAuthToken: String = "",
    val mt5Login: String = "",
    val mt5Broker: String = "Deriv.com Limited",
    val mt5Server: String = "",
    val mt5Symbol: String = "XAUUSD",
    val instrumentLockGeneration: Int = 1,
    val mt5LotSize: Double = 0.01,
    val chartScannerEnabled: Boolean = true,
    val autoShareSignalsEnabled: Boolean = false,
    val signalWebhookUrl: String = "",
    val paperMode: Boolean = false,
    val demoArmed: Boolean = true,
    val agentsPaused: Boolean = false,
    val newEntriesStopped: Boolean = false,
    val killSwitchActive: Boolean = false,
    val riskConfig: RiskConfig = RiskConfig(),
    val bridgeSessionActive: Boolean = true,
    val backgroundMonitorEnabled: Boolean = false,
    val tokenDecryptionError: Boolean = false
)

class TokenCryptoStore(context: Context) {

    private val appContext = context.applicationContext
    private val dataStore: DataStore<Preferences> = getOrCreateDataStore(appContext)

    companion object {
        private const val TAG = "TokenCryptoStore"
        private const val STORE_NAME = "aegis_secure_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "aegis_token_master_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        private val dataStores = ConcurrentHashMap<String, DataStore<Preferences>>()
        private val robolectricTestKeys = ConcurrentHashMap<String, SecretKey>()

        private fun getOrCreateDataStore(appContext: Context): DataStore<Preferences> {
            val targetFile = File(appContext.filesDir, "datastore/$STORE_NAME.preferences_pb")
            val cacheKey = targetFile.absolutePath
            return dataStores.getOrPut(cacheKey) {
                PreferenceDataStoreFactory.create(
                    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                    produceFile = { targetFile }
                )
            }
        }

        private val KEY_CONNECTION_TYPE = stringPreferencesKey("connection_type")
        private val KEY_DERIV_APP_ID = stringPreferencesKey("deriv_app_id")
        private val KEY_DERIV_TOKEN_ENC = stringPreferencesKey("deriv_token_enc")
        private val KEY_BRIDGE_URL = stringPreferencesKey("bridge_url")
        private val KEY_BRIDGE_TOKEN_ENC = stringPreferencesKey("bridge_token_enc")
        private val KEY_MT5_LOGIN = stringPreferencesKey("mt5_login")
        private val KEY_LEGACY_MT5_PASSWORD_ENC = stringPreferencesKey("mt5_password_enc")
        private val KEY_MT5_BROKER = stringPreferencesKey("mt5_broker")
        private val KEY_MT5_SERVER = stringPreferencesKey("mt5_server")
        private val KEY_MT5_SYMBOL = stringPreferencesKey("mt5_symbol")
        private val KEY_LOCK_GENERATION = intPreferencesKey("instrument_lock_generation")
        private val KEY_MT5_LOT_SIZE = doublePreferencesKey("mt5_lot_size")
        private val KEY_LEGACY_AUTO_EXECUTE = booleanPreferencesKey("auto_execute_enabled")
        private val KEY_LEGACY_ALLOW_LIVE_MT5 = booleanPreferencesKey("allow_live_mt5_auto_execute")
        private val KEY_CHART_SCANNER = booleanPreferencesKey("chart_scanner_enabled")
        private val KEY_AUTO_SHARE_SIGNALS = booleanPreferencesKey("auto_share_signals_enabled")
        private val KEY_SIGNAL_WEBHOOK_URL = stringPreferencesKey("signal_webhook_url")
        private val KEY_PAPER_MODE = booleanPreferencesKey("paper_mode")
        private val KEY_DEMO_ARMED = booleanPreferencesKey("demo_armed")
        private val KEY_AGENTS_PAUSED = booleanPreferencesKey("agents_paused")
        private val KEY_NEW_ENTRIES_STOPPED = booleanPreferencesKey("new_entries_stopped")
        private val KEY_KILL_SWITCH = booleanPreferencesKey("kill_switch_active")

        private val KEY_RISK_PER_BASKET = doublePreferencesKey("risk_per_basket_pct")
        private val KEY_MAX_OPEN_RISK = doublePreferencesKey("max_open_risk_pct")
        private val KEY_MAX_POSITIONS = intPreferencesKey("max_concurrent_positions")
        private val KEY_MAX_ENTRIES_BASKET = intPreferencesKey("max_entries_per_basket")
        private val KEY_MAX_DAILY_DD = doublePreferencesKey("max_daily_dd_pct")
        private val KEY_MAX_PEAK_DD = doublePreferencesKey("max_peak_dd_pct")
        private val KEY_MAX_SPREAD = doublePreferencesKey("max_spread_points")
        private val KEY_BRIDGE_SESSION_ACTIVE = booleanPreferencesKey("bridge_session_active")
        private val KEY_BACKGROUND_MONITOR_ENABLED = booleanPreferencesKey("background_monitor_enabled")
    }

    val configFlow: Flow<StoredConnectionConfig> = dataStore.data.map { prefs ->
        val connTypeName = prefs[KEY_CONNECTION_TYPE] ?: ConnectionType.AEGIS_BRIDGE.name
        val connType = runCatching { ConnectionType.valueOf(connTypeName) }
            .getOrDefault(ConnectionType.AEGIS_BRIDGE)

        val storedBroker = prefs[KEY_MT5_BROKER]?.trim().orEmpty()
        val normalizedBroker = when {
            storedBroker.isBlank() -> "Deriv.com Limited"
            storedBroker.equals("Deriv (SVG) LLC", ignoreCase = true) -> "Deriv.com Limited"
            else -> storedBroker
        }

        val storedServer = prefs[KEY_MT5_SERVER]?.trim().orEmpty()
        // Never treat legacy hardcoded "Deriv-Demo" placeholder as an intentional override
        val normalizedServer = if (storedServer == "Deriv-Demo") "" else storedServer

        val (derivTok, derivDecryptErr) = decryptString(prefs[KEY_DERIV_TOKEN_ENC])
        val (bridgeTok, bridgeDecryptErr) = decryptString(prefs[KEY_BRIDGE_TOKEN_ENC])

        StoredConnectionConfig(
            connectionType = connType,
            derivAppId = prefs[KEY_DERIV_APP_ID] ?: "1089",
            derivApiToken = derivTok,
            bridgeBaseUrl = prefs[KEY_BRIDGE_URL] ?: "",
            bridgeAuthToken = bridgeTok,
            mt5Login = prefs[KEY_MT5_LOGIN] ?: "",
            mt5Broker = normalizedBroker,
            mt5Server = normalizedServer,
            mt5Symbol = normalizeSupportedInstrument(prefs[KEY_MT5_SYMBOL]) ?: "XAUUSD",
            instrumentLockGeneration = (prefs[KEY_LOCK_GENERATION] ?: 1).coerceAtLeast(1),
            mt5LotSize = prefs[KEY_MT5_LOT_SIZE] ?: 0.01,
            chartScannerEnabled = prefs[KEY_CHART_SCANNER] ?: true,
            autoShareSignalsEnabled = prefs[KEY_AUTO_SHARE_SIGNALS] ?: false,
            signalWebhookUrl = prefs[KEY_SIGNAL_WEBHOOK_URL] ?: "",
            paperMode = prefs[KEY_PAPER_MODE] ?: false,
            demoArmed = prefs[KEY_DEMO_ARMED] ?: true,
            agentsPaused = prefs[KEY_AGENTS_PAUSED] ?: false,
            newEntriesStopped = prefs[KEY_NEW_ENTRIES_STOPPED] ?: false,
            killSwitchActive = prefs[KEY_KILL_SWITCH] ?: false,
            riskConfig = RiskConfig(
                riskPerBasketPct = prefs[KEY_RISK_PER_BASKET] ?: 0.10,
                maxTotalOpenRiskPct = prefs[KEY_MAX_OPEN_RISK] ?: 0.30,
                maxConcurrentPositions = prefs[KEY_MAX_POSITIONS] ?: 3,
                maxEntriesPerBasket = prefs[KEY_MAX_ENTRIES_BASKET] ?: 3,
                maxDailyDrawdownPct = prefs[KEY_MAX_DAILY_DD] ?: 2.0,
                maxPeakDrawdownPct = prefs[KEY_MAX_PEAK_DD] ?: 5.0,
                maxSpreadPoints = prefs[KEY_MAX_SPREAD] ?: 85.0
            ),
            bridgeSessionActive = prefs[KEY_BRIDGE_SESSION_ACTIVE] ?: true,
            backgroundMonitorEnabled = prefs[KEY_BACKGROUND_MONITOR_ENABLED] ?: false,
            tokenDecryptionError = derivDecryptErr || bridgeDecryptErr
        )
    }

    suspend fun saveDerivCredentials(appId: String, apiToken: String) {
        val cleanToken = apiToken.trim()
        val encrypted = if (cleanToken.isEmpty()) "" else encryptString(cleanToken)
        dataStore.edit { prefs ->
            prefs[KEY_CONNECTION_TYPE] = ConnectionType.DERIV_WEBSOCKET.name
            prefs[KEY_DERIV_APP_ID] = appId.trim().ifBlank { "1089" }
            if (encrypted != null) {
                prefs[KEY_DERIV_TOKEN_ENC] = encrypted
            }
            prefs.remove(KEY_LEGACY_MT5_PASSWORD_ENC)
            prefs.remove(KEY_LEGACY_AUTO_EXECUTE)
            prefs.remove(KEY_LEGACY_ALLOW_LIVE_MT5)
        }
    }

    suspend fun saveBridgeCredentials(baseUrl: String, authToken: String) {
        val cleanToken = authToken.trim()
        val encrypted = if (cleanToken.isNotEmpty()) encryptString(cleanToken) else null
        dataStore.edit { prefs ->
            prefs[KEY_CONNECTION_TYPE] = ConnectionType.AEGIS_BRIDGE.name
            prefs[KEY_BRIDGE_URL] = baseUrl.trim().trimEnd('/')
            if (encrypted != null) {
                prefs[KEY_BRIDGE_TOKEN_ENC] = encrypted
            }
            prefs[KEY_BRIDGE_SESSION_ACTIVE] = true
            prefs.remove(KEY_LEGACY_MT5_PASSWORD_ENC)
            prefs.remove(KEY_LEGACY_AUTO_EXECUTE)
            prefs.remove(KEY_LEGACY_ALLOW_LIVE_MT5)
        }
    }

    suspend fun saveBridgeSettings(
        login: String,
        broker: String,
        server: String,
        symbol: String,
        lotSize: Double,
        bridgeBaseUrl: String,
        bridgeAuthToken: String
    ) {
        val cleanToken = bridgeAuthToken.trim()
        val encrypted = if (cleanToken.isNotEmpty()) encryptString(cleanToken) else null
        dataStore.edit { prefs ->
            prefs[KEY_CONNECTION_TYPE] = ConnectionType.AEGIS_BRIDGE.name
            prefs[KEY_MT5_LOGIN] = login.trim()
            prefs[KEY_MT5_BROKER] = broker.trim().ifBlank { "Deriv.com Limited" }
            prefs[KEY_MT5_SERVER] = server.trim()
            prefs[KEY_MT5_SYMBOL] = normalizeSupportedInstrument(symbol) ?: "XAUUSD"
            prefs[KEY_MT5_LOT_SIZE] = lotSize.coerceIn(0.01, 50.0)
            prefs[KEY_BRIDGE_URL] = bridgeBaseUrl.trim().trimEnd('/')
            if (encrypted != null) {
                prefs[KEY_BRIDGE_TOKEN_ENC] = encrypted
            }
            prefs[KEY_BRIDGE_SESSION_ACTIVE] = true
            // Wipe any legacy password or persisted execution flags
            prefs.remove(KEY_LEGACY_MT5_PASSWORD_ENC)
            prefs.remove(KEY_LEGACY_AUTO_EXECUTE)
            prefs.remove(KEY_LEGACY_ALLOW_LIVE_MT5)
        }
    }

    suspend fun updateSelectedInstrument(instrument: String, lockGeneration: Int) {
        val normalized = normalizeSupportedInstrument(instrument) ?: return
        dataStore.edit { prefs ->
            prefs[KEY_MT5_SYMBOL] = normalized
            prefs[KEY_LOCK_GENERATION] = lockGeneration.coerceAtLeast(1)
        }
    }

    suspend fun updateAutomationSettings(
        chartScannerEnabled: Boolean? = null,
        autoShareSignalsEnabled: Boolean? = null,
        signalWebhookUrl: String? = null
    ) {
        dataStore.edit { prefs ->
            chartScannerEnabled?.let { prefs[KEY_CHART_SCANNER] = it }
            autoShareSignalsEnabled?.let { prefs[KEY_AUTO_SHARE_SIGNALS] = it }
            signalWebhookUrl?.let { prefs[KEY_SIGNAL_WEBHOOK_URL] = it.trim() }
            prefs.remove(KEY_LEGACY_MT5_PASSWORD_ENC)
            prefs.remove(KEY_LEGACY_AUTO_EXECUTE)
            prefs.remove(KEY_LEGACY_ALLOW_LIVE_MT5)
        }
    }

    suspend fun clearCredentials() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_DERIV_TOKEN_ENC)
            prefs.remove(KEY_BRIDGE_TOKEN_ENC)
            prefs[KEY_BRIDGE_SESSION_ACTIVE] = false
            prefs.remove(KEY_LEGACY_MT5_PASSWORD_ENC)
            prefs.remove(KEY_LEGACY_AUTO_EXECUTE)
            prefs.remove(KEY_LEGACY_ALLOW_LIVE_MT5)
        }
    }

    suspend fun updateBackgroundMonitorEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_BACKGROUND_MONITOR_ENABLED] = enabled
        }
    }

    suspend fun updateBridgeSessionActive(active: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_BRIDGE_SESSION_ACTIVE] = active
        }
    }

    suspend fun updateExecutionSafety(paperMode: Boolean, demoArmed: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_PAPER_MODE] = paperMode
            prefs[KEY_DEMO_ARMED] = if (paperMode) false else demoArmed
        }
    }

    suspend fun updateEngineControls(
        agentsPaused: Boolean? = null,
        newEntriesStopped: Boolean? = null,
        killSwitchActive: Boolean? = null
    ) {
        dataStore.edit { prefs ->
            agentsPaused?.let { prefs[KEY_AGENTS_PAUSED] = it }
            newEntriesStopped?.let { prefs[KEY_NEW_ENTRIES_STOPPED] = it }
            killSwitchActive?.let { prefs[KEY_KILL_SWITCH] = it }
        }
    }

    suspend fun updateRiskConfig(config: RiskConfig) {
        dataStore.edit { prefs ->
            prefs[KEY_RISK_PER_BASKET] = config.riskPerBasketPct
            prefs[KEY_MAX_OPEN_RISK] = config.maxTotalOpenRiskPct
            prefs[KEY_MAX_POSITIONS] = config.maxConcurrentPositions
            prefs[KEY_MAX_ENTRIES_BASKET] = config.maxEntriesPerBasket
            prefs[KEY_MAX_DAILY_DD] = config.maxDailyDrawdownPct
            prefs[KEY_MAX_PEAK_DD] = config.maxPeakDrawdownPct
            prefs[KEY_MAX_SPREAD] = config.maxSpreadPoints
        }
    }

    private fun deleteBrokenKeystoreAlias() {
        if (Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
            robolectricTestKeys.remove("${appContext.filesDir.absolutePath}:$KEY_ALIAS")
        }
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed deleting invalidated Keystore alias", err)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        if (Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
            return runCatching {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            }.getOrNull() ?: run {
                val scopeKey = "${appContext.filesDir.absolutePath}:$KEY_ALIAS"
                robolectricTestKeys.getOrPut(scopeKey) {
                    KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                }
            }
        }

        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        keyStore.getKey(KEY_ALIAS, null)?.let { return it as SecretKey }

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encryptWithCurrentKey(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(1 + iv.size + encrypted.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(encrypted, 0, combined, 1 + iv.size, encrypted.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun encryptString(plainText: String): String? {
        if (plainText.isEmpty()) return ""
        return try {
            encryptWithCurrentKey(plainText)
        } catch (firstErr: Exception) {
            Log.w(TAG, "Primary encryption failed; regenerating Keystore alias and retrying once", firstErr)
            deleteBrokenKeystoreAlias()
            try {
                encryptWithCurrentKey(plainText)
            } catch (retryErr: Exception) {
                Log.e(TAG, "Encryption failed after Keystore alias regeneration", retryErr)
                null
            }
        }
    }

    private fun decryptString(cipherText: String?): Pair<String, Boolean> {
        if (cipherText.isNullOrBlank()) return "" to false
        return try {
            val combined = Base64.decode(cipherText, Base64.NO_WRAP)
            val ivSize = combined[0].toInt()
            if (ivSize <= 0 || 1 + ivSize >= combined.size) {
                return "" to true
            }
            val iv = combined.copyOfRange(1, 1 + ivSize)
            val encrypted = combined.copyOfRange(1 + ivSize, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(encrypted), StandardCharsets.UTF_8) to false
        } catch (e: Exception) {
            Log.e(TAG, "Decryption failed for stored token", e)
            if (e is android.security.keystore.KeyPermanentlyInvalidatedException ||
                e is java.security.UnrecoverableKeyException ||
                e is java.security.InvalidKeyException
            ) {
                deleteBrokenKeystoreAlias()
            }
            "" to true
        }
    }
}
