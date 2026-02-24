package com.whisprphone.ime.runtime

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import com.whisprphone.ime.config.ProfileConfig
import com.whisprphone.ime.config.ProfileManager
import com.whisprphone.ime.config.RuntimeParams
import com.whisprphone.ime.engine.WhisperEngine

/**
 * Manages runtime fallback strategies to keep inference usable.
 * Monitors RTF, memory, and adjusts parameters progressively.
 */
class RuntimeFallbackManager(
    private val context: Context,
    private val profileManager: ProfileManager,
    private val engine: WhisperEngine
) {
    companion object {
        private const val TAG = "RuntimeFallback"
        private const val RTF_THRESHOLD = 1.0     // RTF > 1 means slower than real-time
        private const val RTF_CRITICAL = 1.5      // RTF > 1.5 triggers aggressive fallback
        private const val MEMORY_SAFETY_FACTOR = 1.25 // Need 1.25x model size available
        private const val MAX_CONSECUTIVE_SLOW = 3 // Fallback after 3 consecutive slow inferences
    }

    private var currentParams: RuntimeParams? = null
    private var consecutiveSlowInferences = 0
    private var fallbackLevel = 0 // 0 = none, 1..4 = progressive fallback stages

    /**
     * Listener for fallback events.
     */
    interface FallbackListener {
        fun onFallbackApplied(level: Int, description: String)
        fun onLowMemoryWarning(availableMB: Long, requiredMB: Long)
        fun onModelSwitchRequired(newModelName: String)
    }

    var listener: FallbackListener? = null

    /**
     * Initialize with the current profile's runtime params.
     */
    fun initialize(profile: ProfileConfig, hasVulkan: Boolean) {
        currentParams = RuntimeParams.fromProfile(profile, hasVulkan)
        consecutiveSlowInferences = 0
        fallbackLevel = 0
        Log.i(TAG, "Initialized with profile: ${profile.name}")
    }

    /**
     * Call after each inference to evaluate performance and apply fallbacks if needed.
     * @param rtf The real-time factor of the last inference
     * @return Updated runtime params (may be adjusted)
     */
    fun evaluatePerformance(rtf: Double): RuntimeParams {
        val params = currentParams ?: return RuntimeParams(1, 1, 10, "ggml-tiny.en-q5_1.bin", false)

        if (rtf > RTF_THRESHOLD) {
            consecutiveSlowInferences++
            Log.w(TAG, "Slow inference: RTF=$rtf (consecutive=$consecutiveSlowInferences)")

            if (consecutiveSlowInferences >= MAX_CONSECUTIVE_SLOW || rtf > RTF_CRITICAL) {
                applyNextFallback(params, rtf)
            }
        } else {
            // Reset counter on good performance
            if (consecutiveSlowInferences > 0) {
                Log.i(TAG, "Performance recovered: RTF=$rtf")
            }
            consecutiveSlowInferences = 0
        }

        engine.updateParams(params)
        return params
    }

    /**
     * Apply progressive fallback strategy.
     * Stage 1: Reduce beam size
     * Stage 2: Reduce threads
     * Stage 3: Reduce chunk size
     * Stage 4: Switch to smaller model
     */
    private fun applyNextFallback(params: RuntimeParams, rtf: Double) {
        fallbackLevel++

        when (fallbackLevel) {
            1 -> {
                // Reduce beam size (min 1)
                if (params.beamSize > 1) {
                    params.beamSize = maxOf(1, params.beamSize - 1)
                    val msg = "Reduced beam size to ${params.beamSize}"
                    Log.i(TAG, "Fallback L1: $msg")
                    listener?.onFallbackApplied(1, msg)
                } else {
                    // Skip to next level
                    applyNextFallback(params, rtf)
                }
            }
            2 -> {
                // Reduce threads (min 1)
                if (params.threads > 1) {
                    params.threads = maxOf(1, params.threads - 1)
                    val msg = "Reduced threads to ${params.threads}"
                    Log.i(TAG, "Fallback L2: $msg")
                    listener?.onFallbackApplied(2, msg)
                } else {
                    applyNextFallback(params, rtf)
                }
            }
            3 -> {
                // Reduce chunk size by 25%
                val newChunk = maxOf(5, (params.chunkSeconds * 0.75).toInt())
                if (newChunk < params.chunkSeconds) {
                    params.chunkSeconds = newChunk
                    val msg = "Reduced chunk to ${params.chunkSeconds}s"
                    Log.i(TAG, "Fallback L3: $msg")
                    listener?.onFallbackApplied(3, msg)
                } else {
                    applyNextFallback(params, rtf)
                }
            }
            4 -> {
                // Switch to smaller model
                if (params.model.contains("base")) {
                    params.model = "ggml-tiny.en-q5_1.bin"
                    params.beamSize = 1
                    params.threads = 1
                    params.chunkSeconds = 10
                    val msg = "Switched to lite model"
                    Log.i(TAG, "Fallback L4: $msg")
                    listener?.onFallbackApplied(4, msg)
                    listener?.onModelSwitchRequired(params.model)
                } else {
                    Log.w(TAG, "Already on smallest model, no further fallback possible")
                    listener?.onFallbackApplied(4, "Already on lite model — accuracy may be reduced")
                }
            }
            else -> {
                Log.w(TAG, "Max fallback level reached")
            }
        }

        currentParams = params
        consecutiveSlowInferences = 0
    }

    /**
     * Check available memory and warn if low.
     * @param modelSizeMB Size of current model in MB
     * @return true if memory is sufficient
     */
    fun checkMemory(modelSizeMB: Int): Boolean {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)
        val availableMB = memInfo.availMem / (1024 * 1024)
        val requiredMB = (modelSizeMB * MEMORY_SAFETY_FACTOR).toLong()

        if (availableMB < requiredMB) {
            Log.w(TAG, "Low memory: available=${availableMB}MB, required=${requiredMB}MB")
            listener?.onLowMemoryWarning(availableMB, requiredMB)
            return false
        }
        return true
    }

    /**
     * Reset fallback state (e.g., when user manually changes profile).
     */
    fun reset() {
        consecutiveSlowInferences = 0
        fallbackLevel = 0
    }

    fun getCurrentFallbackLevel(): Int = fallbackLevel
    fun getCurrentParams(): RuntimeParams? = currentParams
}
