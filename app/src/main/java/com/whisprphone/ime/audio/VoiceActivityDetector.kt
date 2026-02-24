package com.whisprphone.ime.audio

import android.util.Log
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Energy-based Voice Activity Detection.
 * Computes RMS energy of audio frames and triggers when voice is detected
 * above a configurable threshold. This is a cheap pre-filter to avoid
 * running whisper inference on silence.
 */
class VoiceActivityDetector(
    private val sampleRate: Int = 16000,
    private val frameDurationMs: Int = 30,
    private var energyThreshold: Float = 0.02f,
    private val silenceTimeoutMs: Long = 1500
) {
    companion object {
        private const val TAG = "VAD"
    }

    private val frameSamples = sampleRate * frameDurationMs / 1000
    private var isSpeaking = false
    private var lastVoiceTimestamp = 0L
    private var speechStartTimestamp = 0L

    /**
     * Listener for VAD state changes.
     */
    interface Listener {
        fun onSpeechStart()
        fun onSpeechEnd(durationMs: Long)
    }

    var listener: Listener? = null

    /**
     * Process a frame of audio samples (float, normalized to [-1.0, 1.0]).
     * Returns true if voice activity is detected.
     */
    fun processFrame(samples: FloatArray, offset: Int = 0, length: Int = samples.size): Boolean {
        val effectiveLength = minOf(length, samples.size - offset)
        if (effectiveLength <= 0) return false

        val rms = computeRMS(samples, offset, effectiveLength)
        val peakAmplitude = computePeak(samples, offset, effectiveLength)
        val now = System.currentTimeMillis()

        val voiceDetected = rms > energyThreshold || peakAmplitude > energyThreshold * 3

        if (voiceDetected) {
            lastVoiceTimestamp = now
            if (!isSpeaking) {
                isSpeaking = true
                speechStartTimestamp = now
                Log.d(TAG, "Speech start (rms=%.4f, peak=%.4f)".format(rms, peakAmplitude))
                listener?.onSpeechStart()
            }
        } else if (isSpeaking && (now - lastVoiceTimestamp) > silenceTimeoutMs) {
            isSpeaking = false
            val duration = now - speechStartTimestamp
            Log.d(TAG, "Speech end (duration=${duration}ms)")
            listener?.onSpeechEnd(duration)
        }

        return isSpeaking
    }

    /**
     * Process a chunk of audio and return the frames where voice was detected.
     * Useful for filtering before sending to inference.
     */
    fun filterVoiceFrames(samples: FloatArray): FloatArray {
        if (samples.isEmpty()) return samples

        val voiceFrames = mutableListOf<Float>()
        var offset = 0

        while (offset < samples.size) {
            val frameEnd = minOf(offset + frameSamples, samples.size)
            val frameLength = frameEnd - offset

            if (processFrame(samples, offset, frameLength)) {
                for (i in offset until frameEnd) {
                    voiceFrames.add(samples[i])
                }
            }
            offset = frameEnd
        }

        return voiceFrames.toFloatArray()
    }

    fun reset() {
        isSpeaking = false
        lastVoiceTimestamp = 0L
        speechStartTimestamp = 0L
    }

    fun isSpeechActive(): Boolean = isSpeaking

    fun setThreshold(threshold: Float) {
        energyThreshold = threshold
    }

    // --- Internal calculations ---

    private fun computeRMS(samples: FloatArray, offset: Int, length: Int): Float {
        var sumSquares = 0.0
        for (i in offset until offset + length) {
            val s = samples[i].toDouble()
            sumSquares += s * s
        }
        return sqrt(sumSquares / length).toFloat()
    }

    private fun computePeak(samples: FloatArray, offset: Int, length: Int): Float {
        var peak = 0f
        for (i in offset until offset + length) {
            val a = abs(samples[i])
            if (a > peak) peak = a
        }
        return peak
    }
}
