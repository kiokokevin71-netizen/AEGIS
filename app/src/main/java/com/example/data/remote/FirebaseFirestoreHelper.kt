package com.example.data.remote

import android.content.Context
import android.util.Log
import com.example.R
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import org.json.JSONArray
import org.json.JSONObject

enum class OperationType {
    CREATE,
    UPDATE,
    DELETE,
    LIST,
    GET,
    WRITE
}

object FirebaseFirestoreHelper {
    private const val TAG = "FirestoreError"

    fun getDatabase(context: Context): FirebaseFirestore {
        val dbId = context.getString(R.string.firestore_database_id)
        return FirebaseFirestore.getInstance(dbId)
    }

    fun handleFirestoreError(
        exception: Throwable,
        operationType: OperationType,
        path: String?
    ) {
        val user = runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
        val providerArray = JSONArray()
        user?.providerData?.forEach { info ->
            providerArray.put(
                JSONObject().apply {
                    put("providerId", info.providerId)
                    put("displayName", info.displayName ?: JSONObject.NULL)
                    put("email", info.email ?: JSONObject.NULL)
                    put("photoUrl", info.photoUrl?.toString() ?: JSONObject.NULL)
                }
            )
        }
        val payload = JSONObject().apply {
            put("error", exception.localizedMessage ?: exception.toString())
            put("operationType", operationType.name.lowercase())
            put("path", path ?: JSONObject.NULL)
            put(
                "authInfo",
                JSONObject().apply {
                    put("userId", user?.uid ?: JSONObject.NULL)
                    put("email", user?.email ?: JSONObject.NULL)
                    put("emailVerified", user?.isEmailVerified ?: false)
                    put("isAnonymous", user?.isAnonymous ?: false)
                    put("tenantId", user?.tenantId ?: JSONObject.NULL)
                    put("providerInfo", providerArray)
                }
            )
        }
        Log.e(TAG, "Firestore Error: $payload", exception)
    }
}

suspend fun <T> com.google.android.gms.tasks.Task<T>.awaitResult(): T =
    kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        addOnCompleteListener { task ->
            if (task.isCanceled) {
                cont.cancel()
            } else {
                val ex = task.exception
                if (ex != null) {
                    cont.resumeWith(Result.failure(ex))
                } else {
                    @Suppress("UNCHECKED_CAST")
                    cont.resumeWith(Result.success(task.result as T))
                }
            }
        }
    }
