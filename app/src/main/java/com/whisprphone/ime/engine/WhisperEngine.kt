package com.whisprphone.ime.engine

import android.util.Log
import com.whisprphone.ime.config.ProfileConfig
import com.whisprphone.ime.config.RuntimeParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Kotlin wrapper for the native whisper.cpp JNI bridge.
 * Manages model lifecycle and provides coroutine-friendly inference API.
 */
class WhisperEngine {

    companion object {
        private const val TAG = "WhisperEngine"

        init {
            System.loadLibrary("whisprphone_jni")
        }
    }

    // --- JNI Native Methods ---
    private external fun nativeInitModel(modelPath: String, nThreads: Int, useVulkan: Boolean): Boolean
    private external fun nativeTranscribe(audioData: FloatArray, sampleRate: Int, beamSize: Int): String
    private external fun nativeRelease()
    private external fun nativeGetRTF(): Double
    private external fun nativeIsModelLoaded(): Boolean

    // --- Current runtime params ---
    private var currentParams: RuntimeParams? = null
    private var isInitialized = false

    /**
     * Initialize the engine with a profile config and model path.
     * Must be called from a background thread.
     */
    suspend fun initialize(
        modelPath: String,
        profile: ProfileConfig,
        hasVulkan: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val params = RuntimeParams.fromProfile(profile, hasVulkan)
            currentParams = params

            Log.i(TAG, "Initializing engine: model=$modelPath, " +
                    "threads=${params.threads}, vulkan=${params.useVulkan}")

            val result = nativeInitModel(modelPath, params.threads, params.useVulkan)

            if (result) {
                isInitialized = true
                Log.i(TAG, "Engine initialized successfully")
            } else {
                // Fallback: if Vulkan failed, try CPU-only
                if (params.useVulkan) {
                    Log.w(TAG, "Vulkan init failed, falling back to CPU")
                    params.useVulkan = false
                    val cpuResult = nativeInitModel(modelPath, params.threads, false)
                    if (cpuResult) {
                        isInitialized = true
                        Log.i(TAG, "Engine initialized with CPU fallback")
                    } else {
                        Log.e(TAG, "Engine initialization failed completely")
                    }
                    return@withContext cpuResult
                }
                Log.e(TAG, "Engine initialization failed")
            }
            result
        } catch (e: Exception) {
            Log.e(TAG, "Exception during initialization", e)
            false
        }
    }

    /**
     * Transcribe audio data. Returns the transcribed text.
     * @param audioData PCM float samples normalized to [-1.0, 1.0]
     * @param sampleRate Audio sample rate (16000 recommended)
     */
    suspend fun transcribe(
        audioData: FloatArray,
        sampleRate: Int = 16000
    ): TranscriptionResult = withContext(Dispatchers.IO) {
        if (!isInitialized) {
            Log.e(TAG, "Engine not initialized")
            return@withContext TranscriptionResult("", 0.0, false)
        }

        val params = currentParams ?: return@withContext TranscriptionResult("", 0.0, false)

        try {
            val text = nativeTranscribe(audioData, sampleRate, params.beamSize)
            val rtf = nativeGetRTF()

            Log.d(TAG, "Transcription result: \"${text.take(50)}...\" RTF=$rtf")

            TranscriptionResult(
                text = text.trim(),
                rtf = rtf,
                success = text.isNotBlank()
            )
        } catch (e: Exception) {
            Log.e(TAG, "Exception during transcription", e)
            TranscriptionResult("", 0.0, false)
        }
    }

    /**
     * Release the model and free native memory.
     */
    fun release() {
        if (isInitialized) {
            try {
                nativeRelease()
                isInitialized = false
                currentParams = null
                Log.i(TAG, "Engine released")
            } catch (e: Exception) {
                Log.e(TAG, "Exception during release", e)
            }
        }
    }

    /**
     * Update runtime parameters (used by fallback manager).
     */
    fun updateParams(params: RuntimeParams) {
        currentParams = params
    }

    fun getCurrentParams(): RuntimeParams? = currentParams
    fun isModelLoaded(): Boolean = isInitialized && nativeIsModelLoaded()
    fun getLastRTF(): Double = if (isInitialized) nativeGetRTF() else 0.0
}

/**
 * Result of a transcription operation.
 */
data class TranscriptionResult(
    val text: String,
    val rtf: Double,
    val success: Boolean
)
