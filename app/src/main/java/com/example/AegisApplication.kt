package com.example

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.data.remote.AegisBridgeClient
import com.example.data.remote.BridgeConnectionManager
import com.example.security.TokenCryptoStore

class AegisApplication : Application() {

    val cryptoStore: TokenCryptoStore by lazy { TokenCryptoStore(this) }
    val bridgeClient: AegisBridgeClient by lazy { AegisBridgeClient() }
    val bridgeConnectionManager: BridgeConnectionManager by lazy {
        BridgeConnectionManager(
            context = this,
            cryptoStore = cryptoStore,
            bridgeClient = bridgeClient,
            enableSystemCallbacks = true
        )
    }

    private val processLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            bridgeConnectionManager.onAppResumed()
        }

        override fun onStop(owner: LifecycleOwner) {
            bridgeConnectionManager.onAppBackgrounded()
        }
    }

    override fun onCreate() {
        super.onCreate()
        bridgeConnectionManager.initialize()
        registerProcessLifecycleObserver()
    }

    private fun registerProcessLifecycleObserver() {
        val registerBlock = Runnable {
            runCatching {
                ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleObserver)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            registerBlock.run()
        } else {
            Handler(Looper.getMainLooper()).post(registerBlock)
        }
    }
}
