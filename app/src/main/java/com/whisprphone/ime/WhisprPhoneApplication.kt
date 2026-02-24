package com.whisprphone.ime

import android.app.Application
import android.util.Log
import com.whisprphone.ime.config.ProfileManager
import com.whisprphone.ime.engine.WhisperEngine
import com.whisprphone.ime.model.ModelManager
import kotlinx.coroutines.*

/**
 * Application class for WhisprPhone.
 * Initializes core services and runs first-time device capability detection.
 */
class WhisprPhoneApplication : Application() {

    companion object {
        private const val TAG = "WhisprPhoneApp"
        lateinit var instance: WhisprPhoneApplication
            private set
    }

    lateinit var profileManager: ProfileManager
        private set
    lateinit var modelManager: ModelManager
        private set
    lateinit var engine: WhisperEngine
        private set

    private val appScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    override fun onCreate() {
        super.onCreate()
        instance = this

        profileManager = ProfileManager(this)
        modelManager = ModelManager(this)
        engine = WhisperEngine()

        // Run capability detection on first launch
        if (!profileManager.isCapabilitiesDetected()) {
            appScope.launch {
                Log.i(TAG, "First launch — detecting device capabilities")
                val capabilities = profileManager.detectCapabilities()
                val profile = profileManager.pickProfile(capabilities)
                profileManager.saveSelectedProfile(profile.name)
                Log.i(TAG, "Auto-selected profile: ${profile.name} (model: ${profile.model})")
            }
        }
    }
}
