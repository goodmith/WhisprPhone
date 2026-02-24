package com.whisprphone.ime

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.whisprphone.ime.audio.AudioCaptureManager
import com.whisprphone.ime.audio.AudioChunk
import com.whisprphone.ime.config.ProfileConfig
import com.whisprphone.ime.engine.WhisperEngine
import com.whisprphone.ime.model.ModelManager
import com.whisprphone.ime.runtime.RuntimeFallbackManager
import com.whisprphone.ime.config.ProfileManager
import com.whisprphone.ime.logging.DevTelemetry
import com.whisprphone.ime.settings.SettingsActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/**
 * Main Input Method Service for WhisprPhone.
 * Push-to-talk style: tap mic to record, tap "Send" to process immediately.
 */
class WhisprIMEService : InputMethodService() {

    companion object {
        private const val TAG = "WhisprIME"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "whisprphone_recording"
        private const val PREFS_NAME = "whisprphone_prefs"
    }

    // --- Core components ---
    private lateinit var profileManager: ProfileManager
    private lateinit var modelManager: ModelManager
    private lateinit var engine: WhisperEngine
    private lateinit var fallbackManager: RuntimeFallbackManager
    private lateinit var audioCaptureManager: AudioCaptureManager
    private lateinit var telemetry: DevTelemetry

    // --- UI views ---
    private var micButton: ImageButton? = null
    private var sendButton: Button? = null
    private var statusText: TextView? = null
    private var modeText: TextView? = null
    private var progressBar: ProgressBar? = null
    private var statusDot: View? = null
    private var switchKeyboardButton: ImageButton? = null
    private var settingsButton: ImageButton? = null

    // --- State ---
    private var isListening = false
    private var currentProfile: ProfileConfig? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var inferenceJob: Job? = null
    private var statusResetJob: Job? = null

    // --- Lifecycle ---

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "WhisprIME Service created")

        createNotificationChannel()

        val app = application as WhisprPhoneApplication
        profileManager = app.profileManager
        modelManager = app.modelManager
        engine = app.engine
        fallbackManager = RuntimeFallbackManager(this, profileManager, engine)
        telemetry = DevTelemetry(this)

        serviceScope.launch {
            initializeEngine()
        }
    }

    override fun onCreateInputView(): View {
        val view = LayoutInflater.from(this).inflate(R.layout.keyboard_view, null)

        micButton = view.findViewById(R.id.btn_mic)
        sendButton = view.findViewById(R.id.btn_send)
        statusText = view.findViewById(R.id.tv_status)
        modeText = view.findViewById(R.id.tv_mode)
        progressBar = view.findViewById(R.id.progress_bar)
        statusDot = view.findViewById(R.id.status_dot)
        switchKeyboardButton = view.findViewById(R.id.btn_switch_keyboard)
        settingsButton = view.findViewById(R.id.btn_settings)

        micButton?.setOnClickListener { toggleListening() }

        // Send button: flush audio and process immediately
        sendButton?.setOnClickListener {
            if (isListening && ::audioCaptureManager.isInitialized) {
                audioCaptureManager.flushCurrentAudio()
                updateStatus("Processing speech…", StatusState.PROCESSING)
                showProgress(true)
            }
        }

        // Switch keyboard: show input method picker
        switchKeyboardButton?.setOnClickListener {
            switchKeyboard()
        }

        // Settings button: open settings activity
        settingsButton?.setOnClickListener {
            val intent = Intent(this, SettingsActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        }

        updateUI()
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        updateUI()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        stopListening()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopListening()
        serviceScope.cancel()
        engine.release()
        telemetry.flush()
        Log.i(TAG, "WhisprIME Service destroyed")
    }

    // --- Switch Keyboard ---

    private fun switchKeyboard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // API 28+: switch to previous input method
            switchToPreviousInputMethod()
        } else {
            // Older: show the input method picker
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
    }

    // --- Notification & Foreground Service ---

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Voice Recording",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows when WhisprPhone is actively listening"
                setShowBadge(false)
                setSound(null, null)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildRecordingNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("WhisprPhone")
            .setContentText("Listening for voice input...")
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun startForegroundRecording() {
        try {
            val notification = buildRecordingNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start foreground service", e)
        }
    }

    private fun stopForegroundRecording() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop foreground service", e)
        }
    }

    // --- Engine Initialization ---

    private suspend fun initializeEngine() {
        currentProfile = profileManager.getSelectedProfile()
        val profile = currentProfile ?: return

        val effectiveModel = profileManager.getEffectiveModel()

        if (!modelManager.isModelAvailable(effectiveModel)) {
            updateStatus("Model not downloaded", StatusState.IDLE)
            return
        }

        fallbackManager.initialize(profile, profileManager.getSavedCapabilities()?.hasVulkan ?: false)
        if (!fallbackManager.checkMemory(profile.modelSizeMB)) {
            updateStatus("Low memory — switch to Lite", StatusState.IDLE)
            return
        }

        val runtimeProfile = applyPerformanceMode(profile)
        val modelPath = modelManager.getModelPath(effectiveModel)
        val hasVulkan = profileManager.getSavedCapabilities()?.hasVulkan ?: false

        val success = engine.initialize(modelPath, runtimeProfile, hasVulkan)
        if (success) {
            updateStatus("Ready — tap mic", StatusState.IDLE)
            Log.i(TAG, "Engine ready with model: $effectiveModel")
        } else {
            updateStatus("Engine init failed", StatusState.IDLE)
        }
    }

    private fun applyPerformanceMode(profile: ProfileConfig): ProfileConfig {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val perfMode = prefs.getBoolean("performance_mode", false)
        if (!perfMode || profileManager.getSelectedProfileName() == "lite") return profile

        val caps = profileManager.getSavedCapabilities()
        val maxThreads = minOf(Runtime.getRuntime().availableProcessors(), 8)

        return ProfileConfig(
            name = profile.name,
            minCores = profile.minCores,
            minRamMB = profile.minRamMB,
            model = profile.model,
            modelSizeMB = profile.modelSizeMB,
            backendPreference = if (caps?.hasVulkan == true) listOf("vulkan", "cpu") else profile.backendPreference,
            threads = maxThreads,
            beamSize = minOf(profile.beamSize + 2, 8),
            sampleRate = profile.sampleRate,
            chunkSeconds = profile.chunkSeconds
        )
    }

    // --- Recording / Inference ---

    private fun toggleListening() {
        if (isListening) {
            // Stop and flush: process whatever is captured
            if (::audioCaptureManager.isInitialized) {
                audioCaptureManager.flushCurrentAudio()
            }
            stopListening()
        } else {
            startListening()
        }
    }

    private fun startListening() {
        if (!hasAudioPermission()) {
            updateStatus("Mic permission required", StatusState.IDLE)
            return
        }

        if (!engine.isModelLoaded()) {
            updateStatus("Model not loaded", StatusState.IDLE)
            return
        }

        val profile = currentProfile ?: return

        startForegroundRecording()

        audioCaptureManager = AudioCaptureManager(
            sampleRate = profile.sampleRate,
            chunkSeconds = profile.chunkSeconds
        )

        val started = audioCaptureManager.startRecording()
        if (!started) {
            stopForegroundRecording()
            updateStatus("Failed to start mic", StatusState.IDLE)
            return
        }

        isListening = true
        updateStatus("Listening… tap Send when done", StatusState.LISTENING)
        updateMicButton(true)
        showSendButton(true)

        inferenceJob = serviceScope.launch {
            audioCaptureManager.audioChunks.collectLatest { chunk ->
                processAudioChunk(chunk)
            }
        }
    }

    private fun stopListening() {
        if (!isListening) return

        isListening = false
        inferenceJob?.cancel()
        inferenceJob = null

        if (::audioCaptureManager.isInitialized) {
            audioCaptureManager.stopRecording()
        }

        stopForegroundRecording()
        updateStatus("Ready — tap mic", StatusState.IDLE)
        updateMicButton(false)
        showSendButton(false)
    }

    private suspend fun processAudioChunk(chunk: AudioChunk) {
        updateStatus("Processing speech…", StatusState.PROCESSING)
        showProgress(true)

        val startTime = System.currentTimeMillis()
        val result = engine.transcribe(chunk.samples, chunk.sampleRate)
        val inferenceTimeMs = System.currentTimeMillis() - startTime

        showProgress(false)

        if (result.success && result.text.isNotBlank()) {
            commitText(result.text)
            updateStatus("Transcribed ✓", StatusState.DONE)

            statusResetJob?.cancel()
            statusResetJob = serviceScope.launch {
                delay(1500)
                if (isListening) {
                    updateStatus("Listening… tap Send when done", StatusState.LISTENING)
                }
            }

            telemetry.logInference(
                profileName = currentProfile?.name ?: "unknown",
                modelName = currentProfile?.model ?: "unknown",
                audioSeconds = chunk.durationSeconds,
                inferenceTimeMs = inferenceTimeMs,
                rtf = result.rtf
            )
        } else {
            updateStatus("No speech detected", StatusState.IDLE)

            statusResetJob?.cancel()
            statusResetJob = serviceScope.launch {
                delay(1000)
                if (isListening) {
                    updateStatus("Listening… tap Send when done", StatusState.LISTENING)
                }
            }
        }

        val updatedParams = fallbackManager.evaluatePerformance(result.rtf)
        engine.updateParams(updatedParams)
    }

    private fun commitText(text: String) {
        val ic = currentInputConnection ?: return
        val formattedText = if (text.isNotEmpty()) "$text " else text
        ic.commitText(formattedText, 1)
        Log.d(TAG, "Committed text: \"${formattedText.take(50)}\"")
    }

    // --- UI Updates ---

    private enum class StatusState {
        IDLE, LISTENING, PROCESSING, DONE
    }

    private fun updateStatus(status: String, state: StatusState) {
        serviceScope.launch(Dispatchers.Main) {
            statusText?.text = status
            val dotDrawable = when (state) {
                StatusState.IDLE -> R.drawable.status_dot_idle
                StatusState.LISTENING -> R.drawable.status_dot_listening
                StatusState.PROCESSING -> R.drawable.status_dot_processing
                StatusState.DONE -> R.drawable.status_dot_done
            }
            statusDot?.setBackgroundResource(dotDrawable)
        }
    }

    private fun updateMicButton(isActive: Boolean) {
        serviceScope.launch(Dispatchers.Main) {
            micButton?.isSelected = isActive
            micButton?.contentDescription = if (isActive) "Stop listening" else "Start listening"
        }
    }

    private fun showSendButton(show: Boolean) {
        serviceScope.launch(Dispatchers.Main) {
            sendButton?.visibility = if (show) View.VISIBLE else View.GONE
        }
    }

    private fun showProgress(show: Boolean) {
        serviceScope.launch(Dispatchers.Main) {
            progressBar?.visibility = if (show) View.VISIBLE else View.GONE
        }
    }

    private fun updateUI() {
        serviceScope.launch(Dispatchers.Main) {
            val profile = currentProfile
            val perfMode = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getBoolean("performance_mode", false)

            val profileLabel = profile?.name?.replaceFirstChar { it.uppercase() } ?: "Not configured"
            modeText?.text = if (perfMode && profile?.name != "lite") {
                "$profileLabel ⚡"
            } else {
                profileLabel
            }

            if (!engine.isModelLoaded()) {
                statusText?.text = "Tap to setup"
                statusDot?.setBackgroundResource(R.drawable.status_dot_idle)
            }
        }
    }

    private fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }
}
