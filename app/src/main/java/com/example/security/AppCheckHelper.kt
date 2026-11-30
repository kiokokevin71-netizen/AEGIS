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
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val META_PREFS_NAME = "aegis_appcheck_meta"
private const val META_EXPLICIT_DEBUG_SECRET = "explicit_debug_secret_installed"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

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

private fun hasStoredDebugSecret(context: Context, persistenceKey: String?): Boolean {
    if (persistenceKey.isNullOrBlank()) return false
    val debugPrefs = context.getSharedPreferences("$DEBUG_STORE_PREFIX$persistenceKey", Context.MODE_PRIVATE)
    return !debugPrefs.getString(DEBUG_SECRET_KEY, null).isNullOrBlank()
}

fun clearStoredDebugSecret(context: Context) {
    val persistenceKey = runCatching {
        if (FirebaseApp.getApps(context).isNotEmpty()) FirebaseApp.getInstance().persistenceKey else null
    }.getOrNull()
    if (!persistenceKey.isNullOrBlank()) {
        val debugPrefs = context.getSharedPreferences("$DEBUG_STORE_PREFIX$persistenceKey", Context.MODE_PRIVATE)
        if (debugPrefs.contains(DEBUG_SECRET_KEY)) {
            debugPrefs.edit().remove(DEBUG_SECRET_KEY).commit()
        }
    }
    val metaPrefs = context.getSharedPreferences(META_PREFS_NAME, Context.MODE_PRIVATE)
    if (metaPrefs.contains(META_EXPLICIT_DEBUG_SECRET)) {
        metaPrefs.edit().remove(META_EXPLICIT_DEBUG_SECRET).commit()
    }
}

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        val persistenceKey = runCatching { FirebaseApp.getInstance().persistenceKey }.getOrNull()
        val siteKey = resolveRecaptchaSiteKey(context)

        if (BuildConfig.DEBUG) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.trim()?.takeIf { it.isNotEmpty() }

            if (debugToken != null && !persistenceKey.isNullOrBlank()) {
                val prefs = context.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                // Synchronous commit() is required before installing DebugAppCheckProviderFactory
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully from launch Intent.")

                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    DebugAppCheckProviderFactory.getInstance()
                )
                Log.d(TAG, "DebugAppCheckProviderFactory installed with explicit debug token.")
                return
            }

            // On physical phones running a debug APK (no FIREBASE_APPCHECK_DEBUG_TOKEN Intent extra),
            // clear any stale/backed-up debug secret so DebugAppCheckProviderFactory cannot send an
            // unregistered UUID (HTTP 403 / "Too many attempts"), and use the provisioned reCAPTCHA key.
            if (siteKey.isNotBlank()) {
                clearStoredDebugSecret(context)
                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                )
                Log.d(TAG, "RecaptchaAppCheckProviderFactory installed for debug build without Intent debug token.")
                return
            }

            Log.w(TAG, "No FIREBASE_APPCHECK_DEBUG_TOKEN and no recaptcha_site_key; falling back to DebugAppCheckProviderFactory.")
            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
        } else {
            if (siteKey.isNotBlank()) {
                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                )
                Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
            } else {
                Log.e(TAG, "recaptcha_site_key string resource not found or blank; App Check attestation will fail.")
            }
        }
    } catch (t: Throwable) {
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

    return if (BuildConfig.DEBUG && (hasDebugSecret || !hasRecaptcha)) {
        val msg = when {
            !initialized -> "FirebaseApp is not initialized. Verify app/google-services.json matches ${context.packageName}."
            !hasDebugSecret -> "DebugAppCheckProviderFactory active without a provisioned Intent debug secret or recaptcha_site_key."
            else -> "DebugAppCheckProviderFactory configured with provisioned debug secret."
        }
        AppCheckDiagnostics(
            firebaseInitialized = initialized,
            isDebugBuild = true,
            providerConfigured = initialized,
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
        }
        AppCheckDiagnostics(
            firebaseInitialized = initialized,
            isDebugBuild = BuildConfig.DEBUG,
            providerConfigured = initialized && hasRecaptcha,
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
                                clearStoredDebugSecret(context)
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
