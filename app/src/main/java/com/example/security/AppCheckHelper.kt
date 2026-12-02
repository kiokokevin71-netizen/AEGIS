package com.example.security

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val APPCHECK_TOKEN_STORE_PREFIX = "com.google.firebase.appcheck.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val META_PREFS_NAME = "aegis_appcheck_meta"
private const val META_EXPLICIT_DEBUG_SECRET = "explicit_debug_secret_installed"
private const val META_INSTALL_SIGNATURE = "explicit_debug_install_signature"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

@Volatile
private var installedProviderName: String? = null

@Volatile
private var installedDebugToken: String? = null

@Volatile
private var launchProvidedDebugToken: Boolean = false

@Volatile
private var lastInitError: String? = null

data class AppCheckDiagnostics(
    val firebaseInitialized: Boolean,
    val isDebugBuild: Boolean,
    val providerConfigured: Boolean,
    val providerName: String,
    val hasDebugSecretStored: Boolean,
    val hasRecaptchaSiteKey: Boolean,
    val tokenAcquired: Boolean? = null,
    val diagnosticMessage: String
)

private fun resolveRecaptchaSiteKey(context: Context): String {
    val resId = context.resources.getIdentifier(
        RECAPTCHA_SITE_KEY_RES,
        "string",
        context.packageName
    )
    if (resId == 0) return ""
    return runCatching { context.getString(resId).trim() }.getOrDefault("")
}

@Suppress("DEPRECATION")
private fun resolveInstallSignature(context: Context): String {
    return runCatching {
        val pkgInfo = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                android.content.pm.PackageManager.PackageInfoFlags.of(0L)
            )
        } else {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        "${pkgInfo.firstInstallTime}:${pkgInfo.lastUpdateTime}"
    }.getOrDefault("unknown")
}

private fun hasStoredDebugSecret(context: Context, persistenceKey: String?): Boolean {
    if (!persistenceKey.isNullOrBlank()) {
        val debugPrefs = context.getSharedPreferences("$DEBUG_STORE_PREFIX$persistenceKey", Context.MODE_PRIVATE)
        if (!debugPrefs.getString(DEBUG_SECRET_KEY, null).isNullOrBlank()) {
            return true
        }
    }
    return false
}

private fun hasTrustedExplicitDebugSecret(context: Context, persistenceKey: String?): Boolean {
    if (!hasStoredDebugSecret(context, persistenceKey)) return false
    val metaPrefs = context.getSharedPreferences(META_PREFS_NAME, Context.MODE_PRIVATE)
    if (!metaPrefs.getBoolean(META_EXPLICIT_DEBUG_SECRET, false)) return false
    val savedSig = metaPrefs.getString(META_INSTALL_SIGNATURE, null)
    val currentSig = resolveInstallSignature(context)
    return !savedSig.isNullOrBlank() && savedSig == currentSig
}

private fun clearPrefsByPrefix(context: Context, prefix: String) {
    runCatching {
        val dataDirPath = context.applicationInfo?.dataDir ?: context.filesDir?.parentFile?.absolutePath
        val prefsDir = if (!dataDirPath.isNullOrBlank()) java.io.File(dataDirPath, "shared_prefs") else null
        prefsDir?.listFiles()?.forEach { file ->
            if (file.name.startsWith(prefix) && file.name.endsWith(".xml")) {
                val prefName = file.name.removeSuffix(".xml")
                context.getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear().commit()
                runCatching { file.delete() }
            }
        }
    }
}

fun clearStoredDebugSecret(context: Context, alsoClearAppCheckCache: Boolean = false) {
    val persistenceKey = runCatching {
        if (FirebaseApp.getApps(context).isNotEmpty()) FirebaseApp.getInstance().persistenceKey else null
    }.getOrNull()
    if (!persistenceKey.isNullOrBlank()) {
        val debugPrefs = context.getSharedPreferences("$DEBUG_STORE_PREFIX$persistenceKey", Context.MODE_PRIVATE)
        if (debugPrefs.contains(DEBUG_SECRET_KEY) || debugPrefs.all.isNotEmpty()) {
            debugPrefs.edit().clear().commit()
        }
        if (alsoClearAppCheckCache) {
            val tokenPrefs = context.getSharedPreferences("$APPCHECK_TOKEN_STORE_PREFIX$persistenceKey", Context.MODE_PRIVATE)
            if (tokenPrefs.all.isNotEmpty()) {
                tokenPrefs.edit().clear().commit()
            }
        }
    }
    clearPrefsByPrefix(context, DEBUG_STORE_PREFIX)
    if (alsoClearAppCheckCache) {
        clearPrefsByPrefix(context, APPCHECK_TOKEN_STORE_PREFIX)
    }
    val metaPrefs = context.getSharedPreferences(META_PREFS_NAME, Context.MODE_PRIVATE)
    if (metaPrefs.contains(META_EXPLICIT_DEBUG_SECRET) || metaPrefs.contains(META_INSTALL_SIGNATURE)) {
        metaPrefs.edit()
            .remove(META_EXPLICIT_DEBUG_SECRET)
            .remove(META_INSTALL_SIGNATURE)
            .commit()
    }
}

fun fallbackToRecaptchaIfDebugActive(context: Context): Boolean {
    if (launchProvidedDebugToken) return false
    val siteKey = resolveRecaptchaSiteKey(context)
    if (siteKey.isBlank()) return false

    val apps = runCatching { FirebaseApp.getApps(context) }.getOrDefault(emptyList())
    if (apps.isEmpty()) return false

    val persistenceKey = runCatching { FirebaseApp.getInstance().persistenceKey }.getOrNull()
    val wasDebug = installedProviderName == "DebugAppCheckProviderFactory" ||
        hasStoredDebugSecret(context, persistenceKey)
    if (!wasDebug) return false

    return try {
        clearStoredDebugSecret(context, alsoClearAppCheckCache = true)
        installedDebugToken = null
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
            RecaptchaAppCheckProviderFactory.getInstance(siteKey)
        )
        installedProviderName = "RecaptchaAppCheckProviderFactory"
        lastInitError = null
        Log.w(TAG, "Switched from DebugAppCheckProviderFactory to RecaptchaAppCheckProviderFactory after debug attestation failure.")
        true
    } catch (t: Throwable) {
        lastInitError = t.localizedMessage ?: t::class.java.simpleName
        Log.e(TAG, "Failed to switch to RecaptchaAppCheckProviderFactory fallback", t)
        false
    }
}

fun configureAppCheck(context: Context, intent: Intent?) {
    lastInitError = null
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        val persistenceKey = runCatching { FirebaseApp.getInstance().persistenceKey }.getOrNull()
        val siteKey = resolveRecaptchaSiteKey(context)

        if (BuildConfig.DEBUG) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.trim()?.takeIf { it.isNotEmpty() }

            if (debugToken != null && !persistenceKey.isNullOrBlank()) {
                launchProvidedDebugToken = true
                val prefs = context.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                // Synchronous commit() is required before installing DebugAppCheckProviderFactory
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                context.getSharedPreferences(META_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(META_EXPLICIT_DEBUG_SECRET, true)
                    .putString(META_INSTALL_SIGNATURE, resolveInstallSignature(context))
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully from launch Intent.")

                if (installedProviderName != "DebugAppCheckProviderFactory" || installedDebugToken != debugToken) {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        DebugAppCheckProviderFactory.getInstance()
                    )
                    installedProviderName = "DebugAppCheckProviderFactory"
                    installedDebugToken = debugToken
                }
                Log.d(TAG, "DebugAppCheckProviderFactory installed with explicit debug token.")
                return
            }

            launchProvidedDebugToken = false

            if (hasTrustedExplicitDebugSecret(context, persistenceKey)) {
                if (installedProviderName != "DebugAppCheckProviderFactory") {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        DebugAppCheckProviderFactory.getInstance()
                    )
                    installedProviderName = "DebugAppCheckProviderFactory"
                    Log.d(TAG, "DebugAppCheckProviderFactory retained for trusted same-install debug secret.")
                }
                return
            }

            // On physical phones running a debug APK (or restored/stale installs without a valid Intent token),
            // wipe any stale/unregistered debug secret and cached token state, then use reCAPTCHA Enterprise.
            if (siteKey.isNotBlank()) {
                val hadLeftoverSecret = hasStoredDebugSecret(context, persistenceKey)
                clearStoredDebugSecret(context, alsoClearAppCheckCache = hadLeftoverSecret)
                installedDebugToken = null
                if (installedProviderName != "RecaptchaAppCheckProviderFactory") {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                    )
                    installedProviderName = "RecaptchaAppCheckProviderFactory"
                    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed for debug build without Intent debug token.")
                }
                return
            }

            Log.w(TAG, "No FIREBASE_APPCHECK_DEBUG_TOKEN and no recaptcha_site_key; falling back to DebugAppCheckProviderFactory.")
            if (installedProviderName != "DebugAppCheckProviderFactory") {
                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    DebugAppCheckProviderFactory.getInstance()
                )
                installedProviderName = "DebugAppCheckProviderFactory"
            }
        } else {
            launchProvidedDebugToken = false
            val hadLeftoverSecret = hasStoredDebugSecret(context, persistenceKey)
            clearStoredDebugSecret(context, alsoClearAppCheckCache = hadLeftoverSecret)
            installedDebugToken = null
            if (siteKey.isNotBlank()) {
                if (installedProviderName != "RecaptchaAppCheckProviderFactory") {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                    )
                    installedProviderName = "RecaptchaAppCheckProviderFactory"
                    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
                }
            } else {
                Log.e(TAG, "recaptcha_site_key string resource not found or blank; App Check attestation will fail.")
            }
        }
    } catch (t: Throwable) {
        lastInitError = t.localizedMessage ?: t::class.java.simpleName
        Log.e(TAG, "Failed to initialize Firebase App Check", t)
    }
}

fun inspectAppCheckConfig(context: Context): AppCheckDiagnostics {
    val apps = runCatching { FirebaseApp.getApps(context) }.getOrDefault(emptyList())
    val initialized = apps.isNotEmpty()
    val siteKey = resolveRecaptchaSiteKey(context)
    val hasRecaptcha = siteKey.isNotBlank()
    val persistenceKey = if (initialized) runCatching { FirebaseApp.getInstance().persistenceKey }.getOrNull() else null
    val hasDebugSecret = initialized && hasStoredDebugSecret(context, persistenceKey)
    val initErrSuffix = lastInitError?.takeIf { it.isNotBlank() }?.let { " Init error: $it" }.orEmpty()
    val effectiveProvider = if (!initialized) {
        installedProviderName ?: if (BuildConfig.DEBUG && !hasRecaptcha) "DebugAppCheckProviderFactory" else "RecaptchaAppCheckProviderFactory"
    } else {
        installedProviderName ?: if (BuildConfig.DEBUG && (hasTrustedExplicitDebugSecret(context, persistenceKey) || !hasRecaptcha)) {
            "DebugAppCheckProviderFactory"
        } else {
            "RecaptchaAppCheckProviderFactory"
        }
    }

    return if (effectiveProvider == "DebugAppCheckProviderFactory") {
        val msg = when {
            !initialized -> "FirebaseApp is not initialized. Verify app/google-services.json matches ${context.packageName}."
            !hasDebugSecret -> "DebugAppCheckProviderFactory active without a provisioned Intent debug secret or recaptcha_site_key."
            else -> "DebugAppCheckProviderFactory configured with provisioned debug secret."
        } + initErrSuffix
        AppCheckDiagnostics(
            firebaseInitialized = initialized,
            isDebugBuild = BuildConfig.DEBUG,
            providerConfigured = initialized && lastInitError == null,
            providerName = "DebugAppCheckProviderFactory",
            hasDebugSecretStored = hasDebugSecret,
            hasRecaptchaSiteKey = hasRecaptcha,
            diagnosticMessage = msg
        )
    } else {
        val msg = when {
            !initialized -> "FirebaseApp is not initialized. Verify app/google-services.json matches ${context.packageName}."
            !hasRecaptcha -> "Missing recaptcha_site_key resource for RecaptchaAppCheckProviderFactory."
            else -> "RecaptchaAppCheckProviderFactory configured with recaptcha_site_key."
        } + initErrSuffix
        AppCheckDiagnostics(
            firebaseInitialized = initialized,
            isDebugBuild = BuildConfig.DEBUG,
            providerConfigured = initialized && hasRecaptcha && lastInitError == null,
            providerName = "RecaptchaAppCheckProviderFactory",
            hasDebugSecretStored = false,
            hasRecaptchaSiteKey = hasRecaptcha,
            diagnosticMessage = msg
        )
    }
}

suspend fun probeAppCheckToken(
    context: Context,
    timeoutMs: Long = 8_000L,
    skipNetworkProbe: Boolean = false
): AppCheckDiagnostics {
    val base = inspectAppCheckConfig(context)
    if (!base.firebaseInitialized || skipNetworkProbe) {
        return base.copy(tokenAcquired = false)
    }

    val probeResult = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { cont ->
            try {
                FirebaseAppCheck.getInstance().getAppCheckToken(false)
                    .addOnSuccessListener { token ->
                        if (cont.isActive) {
                            val ok = token.token.isNotBlank()
                            cont.resume(
                                Pair(
                                    ok,
                                    if (ok) "App Check token acquired cleanly." else "App Check returned an empty token."
                                )
                            )
                        }
                    }
                    .addOnFailureListener { exc ->
                        if (cont.isActive) {
                            Log.e(TAG, "App Check token probe failed", exc)
                            val msg = exc.localizedMessage ?: exc::class.java.simpleName
                            if (base.providerName == "DebugAppCheckProviderFactory" && base.hasRecaptchaSiteKey) {
                                fallbackToRecaptchaIfDebugActive(context)
                            }
                            cont.resume(Pair(false, "App Check token error: $msg"))
                        }
                    }
            } catch (e: Exception) {
                if (cont.isActive) {
                    Log.e(TAG, "App Check probe threw exception", e)
                    cont.resume(Pair(false, "App Check probe failed: ${e.localizedMessage ?: e::class.java.simpleName}"))
                }
            }
        }
    } ?: Pair(false, "Timed out waiting for Firebase App Check token (${timeoutMs}ms).")

    return base.copy(
        tokenAcquired = probeResult.first,
        diagnosticMessage = "${base.diagnosticMessage} | ${probeResult.second}"
    )
}
