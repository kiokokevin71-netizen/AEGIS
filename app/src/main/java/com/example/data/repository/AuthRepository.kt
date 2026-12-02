package com.example.data.remote

import android.content.Context
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.example.R
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext

data class AuthUser(
    val uid: String,
    val email: String?,
    val displayName: String?,
    val photoUrl: String?
)

sealed interface AuthSignInResult {
    data class Success(val user: AuthUser) : AuthSignInResult
    data object Cancelled : AuthSignInResult
    data object NoSavedCredential : AuthSignInResult
    data class Failure(val message: String) : AuthSignInResult
}

class AuthRepository(
    private val context: Context,
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val firestore: FirebaseFirestore = FirebaseFirestoreHelper.getDatabase(context)
) {
    companion object {
        private const val TAG = "AuthRepository"
    }

    private val credentialManager = CredentialManager.create(context)

    val authState: Flow<AuthUser?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            trySend(firebaseAuth.currentUser?.toAuthUser())
        }
        trySend(auth.currentUser?.toAuthUser())
        auth.addAuthStateListener(listener)
        awaitClose { auth.removeAuthStateListener(listener) }
    }

    fun currentUser(): AuthUser? = auth.currentUser?.toAuthUser()

    suspend fun attemptAutoSignIn(activityContext: Context = context): AuthSignInResult {
        if (auth.currentUser != null) {
            return AuthSignInResult.Success(auth.currentUser!!.toAuthUser())
        }
        val webClientId = context.getString(R.string.default_web_client_id)
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(true)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(true)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        return try {
            val result = credentialManager.getCredential(
                request = request,
                context = activityContext
            )
            val credential = result.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleCred = GoogleIdTokenCredential.createFrom(credential.data)
                exchangeTokenWithFirebase(googleCred.idToken)
            } else {
                AuthSignInResult.NoSavedCredential
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GetCredentialCancellationException) {
            Log.w(TAG, "Silent Google auto-sign-in cancelled", e)
            AuthSignInResult.Cancelled
        } catch (e: NoCredentialException) {
            Log.d(TAG, "No previously authorized Google credential found for silent sign-in")
            AuthSignInResult.NoSavedCredential
        } catch (e: GetCredentialException) {
            Log.w(TAG, "Silent Google sign-in skipped: ${e.message}")
            AuthSignInResult.NoSavedCredential
        } catch (e: Exception) {
            Log.w(TAG, "Silent sign-in error", e)
            AuthSignInResult.NoSavedCredential
        }
    }

    suspend fun signInWithGoogle(activityContext: Context): AuthSignInResult {
        val webClientId = context.getString(R.string.default_web_client_id)
        val signInOption = GetSignInWithGoogleOption.Builder(webClientId)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()

        return try {
            val result = credentialManager.getCredential(
                request = request,
                context = activityContext
            )
            val credential = result.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleCred = GoogleIdTokenCredential.createFrom(credential.data)
                exchangeTokenWithFirebase(googleCred.idToken)
            } else {
                AuthSignInResult.Failure("Unsupported credential type returned by Google Sign-In.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GetCredentialCancellationException) {
            Log.w(TAG, "User cancelled Google Sign-In", e)
            AuthSignInResult.Cancelled
        } catch (e: NoCredentialException) {
            Log.w(TAG, "No Google account available on device", e)
            AuthSignInResult.Failure("No Google account found on this device. Add a Google account in system settings.")
        } catch (e: GetCredentialException) {
            Log.e(TAG, "CredentialManager error during Google Sign-In", e)
            AuthSignInResult.Failure(e.localizedMessage ?: "Google Sign-In failed.")
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected Google Sign-In failure", e)
            AuthSignInResult.Failure(e.localizedMessage ?: "Authentication failed.")
        }
    }

    private suspend fun exchangeTokenWithFirebase(idToken: String): AuthSignInResult {
        return try {
            val firebaseCred = GoogleAuthProvider.getCredential(idToken, null)
            val authResult = auth.signInWithCredential(firebaseCred).awaitResult()
            val user = authResult.user ?: return AuthSignInResult.Failure("Firebase returned null user.")
            ensureUserProfile(user)
            AuthSignInResult.Success(user.toAuthUser())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Firebase signInWithCredential failed", e)
            AuthSignInResult.Failure(e.localizedMessage ?: "Firebase authentication failed.")
        }
    }

    private suspend fun ensureUserProfile(user: FirebaseUser) = withContext(Dispatchers.IO) {
        val path = "users/${user.uid}"
        try {
            val profile = buildMap<String, Any> {
                put("uid", user.uid)
                user.email?.take(256)?.let { put("email", it) }
                user.displayName?.take(128)?.let { put("displayName", it) }
                put("updatedAt", FieldValue.serverTimestamp())
            }
            firestore.collection("users").document(user.uid).set(profile).awaitResult()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirebaseFirestoreHelper.handleFirestoreError(e, OperationType.WRITE, path)
        }
    }

    suspend fun signOut(onBeforeSignOut: suspend () -> Unit = {}) {
        withContext(NonCancellable) {
            runCatching { onBeforeSignOut() }
            auth.signOut()
            runCatching {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            }
        }
    }

    private fun FirebaseUser.toAuthUser(): AuthUser {
        return AuthUser(
            uid = uid,
            email = email,
            displayName = displayName,
            photoUrl = photoUrl?.toString()
        )
    }
}
