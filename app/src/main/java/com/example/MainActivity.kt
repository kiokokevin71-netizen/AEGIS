package com.example

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.remote.AuthRepository
import com.example.data.remote.AuthSignInResult
import com.example.data.remote.FirebaseFirestoreHelper
import com.example.data.remote.FirestoreSyncRepository
import com.example.security.configureAppCheck
import com.example.ui.AegisApp
import com.example.ui.AegisViewModel
import com.example.ui.screens.AuthScreen
import com.example.ui.theme.AegisTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val launchOpenRoute = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Step 1: Initialize Firebase App Check with launch intent before UI or ViewModels
        configureAppCheck(this, intent)
        launchOpenRoute.value = intent?.getStringExtra("open_route")

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        setContent {
            AegisTheme {
                val appContext = applicationContext
                val authRepository = remember { AuthRepository(appContext) }
                val firestoreSync = remember {
                    FirestoreSyncRepository(FirebaseFirestoreHelper.getDatabase(appContext))
                }
                val authUser by authRepository.authState.collectAsStateWithLifecycle(
                    initialValue = authRepository.currentUser()
                )

                var isCheckingAuth by remember { mutableStateOf(authRepository.currentUser() == null) }
                var isSigningIn by remember { mutableStateOf(false) }
                var authError by remember { mutableStateOf<String?>(null) }
                val uiScope = rememberCoroutineScope()

                LaunchedEffect(Unit) {
                    if (authRepository.currentUser() == null) {
                        isCheckingAuth = true
                        authRepository.attemptAutoSignIn(this@MainActivity)
                        isCheckingAuth = false
                    } else {
                        isCheckingAuth = false
                    }
                }

                val currentUser = authUser
                if (currentUser == null) {
                    AuthScreen(
                        isChecking = isCheckingAuth,
                        isSigningIn = isSigningIn,
                        errorMessage = authError,
                        onSignInWithGoogle = { activityCtx ->
                            uiScope.launch {
                                isSigningIn = true
                                authError = null
                                when (val res = authRepository.signInWithGoogle(activityCtx)) {
                                    is AuthSignInResult.Success -> Unit
                                    is AuthSignInResult.Cancelled -> Unit
                                    is AuthSignInResult.NoSavedCredential -> {
                                        authError = "No Google credential selected."
                                    }
                                    is AuthSignInResult.Failure -> {
                                        authError = res.message
                                    }
                                }
                                isSigningIn = false
                            }
                        }
                    )
                } else {
                    key(currentUser.uid) {
                        val aegisViewModel: AegisViewModel = viewModel(
                            key = currentUser.uid,
                            factory = AegisViewModel.factory(
                                application = application,
                                authRepository = authRepository,
                                firestoreSync = firestoreSync,
                                activeUid = currentUser.uid
                            )
                        )
                        AegisApp(
                            viewModel = aegisViewModel,
                            signedInEmail = currentUser.email ?: currentUser.displayName ?: currentUser.uid,
                            initialRoute = launchOpenRoute.value
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasExtra("FIREBASE_APPCHECK_DEBUG_TOKEN")) {
            configureAppCheck(this, intent)
        }
        intent.getStringExtra("open_route")?.let { route ->
            launchOpenRoute.value = route
        }
    }
}
