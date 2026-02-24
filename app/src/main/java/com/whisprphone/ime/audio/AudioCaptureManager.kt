package com.whisprphone.ime.audio

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import java.util.concurrent.locks.ReentrantLock
import kotlinx.coroutines.flow.SharedFlow

/**
 * Manages AudioRecord lifecycle, chunked audio capture, and PCM16→float32 conversion.
 * Integrates with VAD to only emit audio chunks containing voice activity.
 */
class AudioCaptureManager(
    private val sampleRate: Int = 16000,
    private val chunkSeconds: Int = 10
) {
    companion object {
        private const val TAG = "AudioCapture"
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT

        /**
         * Convert PCM16 short samples to float32 normalized to [-1.0, 1.0].
         */
        fun pcm16ToFloat(pcm16: ShortArray, length: Int = pcm16.size): FloatArray {
            val floatArray = FloatArray(length)
            for (i in 0 until length) {
                floatArray[i] = pcm16[i].toFloat() / 32768.0f
            }
            return floatArray
        }
    }

    private var audioRecord: AudioRecord? = null
    private var isRecording = false
    private var captureJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    val vad = VoiceActivityDetector(sampleRate)

    // Thread-safe shared buffer for accumulated samples
    private val pendingSamples = mutableListOf<Float>()
    private var pendingHasVoice = false
    private val flushLock = ReentrantLock()

    // Flow of audio chunks ready for inference
    private val _audioChunks = MutableSharedFlow<AudioChunk>(extraBufferCapacity = 4)
    val audioChunks: SharedFlow<AudioChunk> = _audioChunks

    /**
     * Listener for recording state changes.
     */
    interface RecordingListener {
        fun onRecordingStarted()
        fun onRecordingStopped()
        fun onAudioChunkReady(chunk: AudioChunk)
        fun onError(error: String)
    }

    var listener: RecordingListener? = null

    /**
     * Start audio capture. Returns false if permission not granted or AudioRecord init fails.
     */
    fun startRecording(): Boolean {
        if (isRecording) {
            Log.w(TAG, "Already recording")
            return true
        }

        val bufferSize = AudioRecord.getMinBufferSize(sampleRate, CHANNEL_CONFIG, AUDIO_FORMAT)
        if (bufferSize == AudioRecord.ERROR || bufferSize == AudioRecord.ERROR_BAD_VALUE) {
            Log.e(TAG, "Invalid buffer size: $bufferSize")
            listener?.onError("Audio hardware not available")
            return false
        }

        // Use at least 2x the minimum buffer for stability
        val actualBufferSize = maxOf(bufferSize * 2, sampleRate * 2) // At least 1 second buffer

        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                actualBufferSize
            )

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize")
                audioRecord?.release()
                audioRecord = null
                listener?.onError("Microphone initialization failed")
                return false
            }

            audioRecord?.startRecording()
            isRecording = true
            vad.reset()

            // Start capture loop
            captureJob = scope.launch {
                captureLoop()
            }

            Log.i(TAG, "Recording started (sr=$sampleRate, chunk=${chunkSeconds}s)")
            listener?.onRecordingStarted()
            return true

        } catch (e: SecurityException) {
            Log.e(TAG, "Audio permission not granted", e)
            listener?.onError("Microphone permission required")
            return false
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording", e)
            listener?.onError("Failed to start microphone: ${e.message}")
            return false
        }
    }

    /**
     * Stop audio capture and release resources.
     */
    fun stopRecording() {
        if (!isRecording) return

        isRecording = false
        captureJob?.cancel()
        captureJob = null

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping recording", e)
        }
        audioRecord = null

        Log.i(TAG, "Recording stopped")
        listener?.onRecordingStopped()
    }

    /**
     * Main capture loop — reads PCM16 data, converts to float32, runs VAD,
     * and emits chunks when ready.
     */
    private suspend fun captureLoop() {
        val chunkSamples = sampleRate * chunkSeconds
        val readBufferSize = sampleRate / 10 // 100ms reads
        val shortBuffer = ShortArray(readBufferSize)

        // Reset shared buffer
        flushLock.lock()
        try {
            pendingSamples.clear()
            pendingHasVoice = false
        } finally {
            flushLock.unlock()
        }

        while (isRecording && currentCoroutineContext().isActive) {
            val read = audioRecord?.read(shortBuffer, 0, readBufferSize) ?: -1

            if (read > 0) {
                val floatSamples = pcm16ToFloat(shortBuffer, read)
                val voiceDetected = vad.processFrame(floatSamples)

                flushLock.lock()
                try {
                    if (voiceDetected) pendingHasVoice = true
                    for (i in floatSamples.indices) {
                        pendingSamples.add(floatSamples[i])
                    }

                    // Auto-emit chunk when buffer is full
                    if (pendingSamples.size >= chunkSamples) {
                        if (pendingHasVoice) {
                            val chunk = AudioChunk(
                                samples = pendingSamples.toFloatArray(),
                                sampleRate = sampleRate,
                                durationSeconds = pendingSamples.size.toFloat() / sampleRate,
                                hasVoiceActivity = true
                            )
                            pendingSamples.clear()
                            pendingHasVoice = false
                            flushLock.unlock()
                            _audioChunks.emit(chunk)
                            listener?.onAudioChunkReady(chunk)
                            continue // skip the finally unlock
                        } else {
                            Log.d(TAG, "Skipping silent chunk (${pendingSamples.size} samples)")
                            pendingSamples.clear()
                            pendingHasVoice = false
                        }
                    }
                } finally {
                    if (flushLock.isHeldByCurrentThread) flushLock.unlock()
                }
            } else if (read < 0) {
                Log.e(TAG, "AudioRecord read error: $read")
                break
            }
        }

        // Emit any remaining samples on stop
        flushLock.lock()
        try {
            if (pendingSamples.isNotEmpty() && pendingHasVoice) {
                val chunk = AudioChunk(
                    samples = pendingSamples.toFloatArray(),
                    sampleRate = sampleRate,
                    durationSeconds = pendingSamples.size.toFloat() / sampleRate,
                    hasVoiceActivity = true
                )
                pendingSamples.clear()
                pendingHasVoice = false
                _audioChunks.emit(chunk)
                listener?.onAudioChunkReady(chunk)
            }
        } finally {
            flushLock.unlock()
        }
    }

    /**
     * Flush whatever audio has been accumulated so far and emit it
     * as a chunk for immediate processing. Used by the "Send" button.
     */
    fun flushCurrentAudio() {
        scope.launch {
            flushLock.lock()
            try {
                if (pendingSamples.isNotEmpty()) {
                    val chunk = AudioChunk(
                        samples = pendingSamples.toFloatArray(),
                        sampleRate = sampleRate,
                        durationSeconds = pendingSamples.size.toFloat() / sampleRate,
                        hasVoiceActivity = true
                    )
                    pendingSamples.clear()
                    pendingHasVoice = false
                    _audioChunks.emit(chunk)
                    listener?.onAudioChunkReady(chunk)
                    Log.i(TAG, "Flushed ${chunk.samples.size} samples on demand")
                } else {
                    Log.d(TAG, "Nothing to flush")
                }
            } finally {
                flushLock.unlock()
            }
        }
    }

    fun isCurrentlyRecording(): Boolean = isRecording

    fun destroy() {
        stopRecording()
        scope.cancel()
    }


}

/**
 * A chunk of audio data ready for inference.
 */
data class AudioChunk(
    val samples: FloatArray,
    val sampleRate: Int,
    val durationSeconds: Float,
    val hasVoiceActivity: Boolean
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioChunk) return false
        return samples.contentEquals(other.samples) &&
            sampleRate == other.sampleRate &&
            durationSeconds == other.durationSeconds
    }

    override fun hashCode(): Int = samples.contentHashCode()
}
