package com.example.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.ConnectionType
import com.example.domain.model.RiskConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.aegisDataStore: DataStore<Preferences> by preferencesDataStore(name = "aegis_secure_prefs")

/**
 * Persisted non-sensitive connection config + AES-256 Keystore-encrypted bridge/API tokens.
 *
 * Security invariants:
 * - MT5 account passwords are NEVER stored in or transmitted from the Android app.
 * - Automated execution is NEVER persisted as enabled across restarts.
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
    val mt5LotSize: Double = 0.01,
    val chartScannerEnabled: Boolean = false,
    val autoShareSignalsEnabled: Boolean = false,
    val signalWebhookUrl: String = "",
    val paperMode: Boolean = true,
    val demoArmed: Boolean = false,
    val agentsPaused: Boolean = false,
    val newEntriesStopped: Boolean = false,
    val killSwitchActive: Boolean = false,
    val riskConfig: RiskConfig = RiskConfig()
)

class TokenCryptoStore(private val context: Context) {

    companion object {
        private const val TAG = "TokenCryptoStore"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "aegis_token_master_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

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
    }

    val configFlow: Flow<StoredConnectionConfig> = context.aegisDataStore.data.map { prefs ->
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

        StoredConnectionConfig(
            connectionType = connType,
            derivAppId = prefs[KEY_DERIV_APP_ID] ?: "1089",
            derivApiToken = decryptString(prefs[KEY_DERIV_TOKEN_ENC]),
            bridgeBaseUrl = prefs[KEY_BRIDGE_URL] ?: "",
            bridgeAuthToken = decryptString(prefs[KEY_BRIDGE_TOKEN_ENC]),
            mt5Login = prefs[KEY_MT5_LOGIN] ?: "",
            mt5Broker = normalizedBroker,
            mt5Server = normalizedServer,
            mt5Symbol = prefs[KEY_MT5_SYMBOL] ?: "XAUUSD",
            mt5LotSize = prefs[KEY_MT5_LOT_SIZE] ?: 0.01,
            chartScannerEnabled = prefs[KEY_CHART_SCANNER] ?: false,
            autoShareSignalsEnabled = prefs[KEY_AUTO_SHARE_SIGNALS] ?: false,
            signalWebhookUrl = prefs[KEY_SIGNAL_WEBHOOK_URL] ?: "",
            paperMode = prefs[KEY_PAPER_MODE] ?: true,
            demoArmed = prefs[KEY_DEMO_ARMED] ?: false,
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
            )
        )
    }

    suspend fun saveDerivCredentials(appId: String, apiToken: String) {
        context.aegisDataStore.edit { prefs ->
            prefs[KEY_CONNECTION_TYPE] = ConnectionType.DERIV_WEBSOCKET.name
            prefs[KEY_DERIV_APP_ID] = appId.trim().ifBlank { "1089" }
            prefs[KEY_DERIV_TOKEN_ENC] = encryptString(apiToken.trim())
            prefs.remove(KEY_LEGACY_MT5_PASSWORD_ENC)
            prefs.remove(KEY_LEGACY_AUTO_EXECUTE)
            prefs.remove(KEY_LEGACY_ALLOW_LIVE_MT5)
        }
    }

    suspend fun saveBridgeCredentials(baseUrl: String, authToken: String) {
        context.aegisDataStore.edit { prefs ->
            prefs[KEY_CONNECTION_TYPE] = ConnectionType.AEGIS_BRIDGE.name
            prefs[KEY_BRIDGE_URL] = baseUrl.trim().trimEnd('/')
            if (authToken.isNotBlank()) {
                prefs[KEY_BRIDGE_TOKEN_ENC] = encryptString(authToken.trim())
            }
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
        context.aegisDataStore.edit { prefs ->
            prefs[KEY_CONNECTION_TYPE] = ConnectionType.AEGIS_BRIDGE.name
            prefs[KEY_MT5_LOGIN] = login.trim()
            prefs[KEY_MT5_BROKER] = broker.trim().ifBlank { "Deriv.com Limited" }
            prefs[KEY_MT5_SERVER] = server.trim()
            prefs[KEY_MT5_SYMBOL] = symbol.trim().ifBlank { "XAUUSD" }.uppercase()
            prefs[KEY_MT5_LOT_SIZE] = lotSize.coerceIn(0.01, 50.0)
            prefs[KEY_BRIDGE_URL] = bridgeBaseUrl.trim().trimEnd('/')
            if (bridgeAuthToken.isNotBlank()) {
                prefs[KEY_BRIDGE_TOKEN_ENC] = encryptString(bridgeAuthToken.trim())
            }
            // Wipe any legacy password or persisted execution flags
            prefs.remove(KEY_LEGACY_MT5_PASSWORD_ENC)
            prefs.remove(KEY_LEGACY_AUTO_EXECUTE)
            prefs.remove(KEY_LEGACY_ALLOW_LIVE_MT5)
        }
    }

    suspend fun updateAutomationSettings(
        chartScannerEnabled: Boolean? = null,
        autoShareSignalsEnabled: Boolean? = null,
        signalWebhookUrl: String? = null
    ) {
        context.aegisDataStore.edit { prefs ->
            chartScannerEnabled?.let { prefs[KEY_CHART_SCANNER] = it }
            autoShareSignalsEnabled?.let { prefs[KEY_AUTO_SHARE_SIGNALS] = it }
            signalWebhookUrl?.let { prefs[KEY_SIGNAL_WEBHOOK_URL] = it.trim() }
            prefs.remove(KEY_LEGACY_MT5_PASSWORD_ENC)
            prefs.remove(KEY_LEGACY_AUTO_EXECUTE)
            prefs.remove(KEY_LEGACY_ALLOW_LIVE_MT5)
        }
    }

    suspend fun clearCredentials() {
        context.aegisDataStore.edit { prefs ->
            prefs.remove(KEY_DERIV_TOKEN_ENC)
            prefs.remove(KEY_BRIDGE_TOKEN_ENC)
            prefs.remove(KEY_LEGACY_MT5_PASSWORD_ENC)
            prefs.remove(KEY_LEGACY_AUTO_EXECUTE)
            prefs.remove(KEY_LEGACY_ALLOW_LIVE_MT5)
        }
    }

    suspend fun updateExecutionSafety(paperMode: Boolean, demoArmed: Boolean) {
        context.aegisDataStore.edit { prefs ->
            prefs[KEY_PAPER_MODE] = paperMode
            prefs[KEY_DEMO_ARMED] = if (paperMode) false else demoArmed
        }
    }

    suspend fun updateEngineControls(
        agentsPaused: Boolean? = null,
        newEntriesStopped: Boolean? = null,
        killSwitchActive: Boolean? = null
    ) {
        context.aegisDataStore.edit { prefs ->
            agentsPaused?.let { prefs[KEY_AGENTS_PAUSED] = it }
            newEntriesStopped?.let { prefs[KEY_NEW_ENTRIES_STOPPED] = it }
            killSwitchActive?.let { prefs[KEY_KILL_SWITCH] = it }
        }
    }

    suspend fun updateRiskConfig(config: RiskConfig) {
        context.aegisDataStore.edit { prefs ->
            prefs[KEY_RISK_PER_BASKET] = config.riskPerBasketPct
            prefs[KEY_MAX_OPEN_RISK] = config.maxTotalOpenRiskPct
            prefs[KEY_MAX_POSITIONS] = config.maxConcurrentPositions
            prefs[KEY_MAX_ENTRIES_BASKET] = config.maxEntriesPerBasket
            prefs[KEY_MAX_DAILY_DD] = config.maxDailyDrawdownPct
            prefs[KEY_MAX_PEAK_DD] = config.maxPeakDrawdownPct
            prefs[KEY_MAX_SPREAD] = config.maxSpreadPoints
        }
    }

    private fun getOrCreateKey(): SecretKey {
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

    private fun encryptString(plainText: String): String {
        if (plainText.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(1 + iv.size + encrypted.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(encrypted, 0, combined, 1 + iv.size, encrypted.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e(TAG, "Encryption failed", e)
            ""
        }
    }

    private fun decryptString(cipherText: String?): String {
        if (cipherText.isNullOrBlank()) return ""
        return try {
            val combined = Base64.decode(cipherText, Base64.NO_WRAP)
            val ivSize = combined[0].toInt()
            val iv = combined.copyOfRange(1, 1 + ivSize)
            val encrypted = combined.copyOfRange(1 + ivSize, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(encrypted), StandardCharsets.UTF_8)
        } catch (e: Exception) {
            Log.e(TAG, "Decryption failed", e)
            ""
        }
    }
}
