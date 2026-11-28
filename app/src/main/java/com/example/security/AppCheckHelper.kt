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

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        if (BuildConfig.DEBUG) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)

            if (!debugToken.isNullOrEmpty()) {
                val persistenceKey = FirebaseApp.getInstance().persistenceKey
                val prefs = context.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                // Synchronous commit() is required before installing DebugAppCheckProviderFactory
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully from launch Intent.")
            } else {
                Log.w(TAG, "No FIREBASE_APPCHECK_DEBUG_TOKEN extra in launch Intent; using stored debug secret if registered.")
            }

            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        } else {
            val resId = context.resources.getIdentifier(
                RECAPTCHA_SITE_KEY_RES,
                "string",
                context.packageName
            )
            if (resId != 0) {
                val siteKey = context.getString(resId)
                if (siteKey.isNotBlank()) {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                    )
                    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
                } else {
                    Log.e(TAG, "recaptcha_site_key resource string is blank; App Check attestation will fail.")
                }
            } else {
                Log.e(TAG, "recaptcha_site_key string resource not found in package; App Check attestation will fail.")
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}

fun inspectAppCheckConfig(context: Context): AppCheckDiagnostics {
    val apps = runCatching { FirebaseApp.getApps(context) }.getOrDefault(emptyList())
    val initialized = apps.isNotEmpty()
    val resId = context.resources.getIdentifier(RECAPTCHA_SITE_KEY_RES, "string", context.packageName)
    val siteKey = if (resId != 0) runCatching { context.getString(resId) }.getOrDefault("") else ""
    val hasRecaptcha = siteKey.isNotBlank()

    var hasDebugSecret = false
    if (initialized) {
        val persistenceKey = runCatching { FirebaseApp.getInstance().persistenceKey }.getOrNull()
        if (!persistenceKey.isNullOrBlank()) {
            val prefs = context.getSharedPreferences("$DEBUG_STORE_PREFIX$persistenceKey", Context.MODE_PRIVATE)
            hasDebugSecret = !prefs.getString(DEBUG_SECRET_KEY, null).isNullOrBlank()
        }
    }

    return if (BuildConfig.DEBUG) {
        val msg = when {
            !initialized -> "FirebaseApp is not initialized. Verify app/google-services.json matches ${context.packageName}."
            !hasDebugSecret -> "DebugAppCheckProviderFactory active, but no registered debug secret in Intent extra or SharedPreferences."
            else -> "DebugAppCheckProviderFactory configured with stored debug secret."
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
            !hasRecaptcha -> "Release build missing recaptcha_site_key resource for RecaptchaAppCheckProviderFactory."
            else -> "RecaptchaAppCheckProviderFactory configured with recaptcha_site_key."
        }
        AppCheckDiagnostics(
            firebaseInitialized = initialized,
            isDebugBuild = false,
            providerConfigured = initialized && hasRecaptcha,
            providerName = "RecaptchaAppCheckProviderFactory",
            hasDebugSecretStored = false,
            hasRecaptchaSiteKey = hasRecaptcha,
            diagnosticMessage = msg
        )
    }
}

suspend fun probeAppCheckToken(context: Context, timeoutMs: Long = 5_000L): AppCheckDiagnostics {
    val base = inspectAppCheckConfig(context)
    if (!base.firebaseInitialized) return base.copy(tokenAcquired = false)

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
                            cont.resume(
                                Pair(
                                    false,
                                    "App Check token error: ${exc.localizedMessage ?: exc::class.java.simpleName}"
                                )
                            )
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
