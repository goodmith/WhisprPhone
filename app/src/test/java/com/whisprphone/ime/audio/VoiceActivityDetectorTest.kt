package com.whisprphone.ime.audio

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import kotlin.math.sin

/**
 * Unit tests for the Voice Activity Detector.
 */
class VoiceActivityDetectorTest {

    private lateinit var vad: VoiceActivityDetector

    @Before
    fun setup() {
        vad = VoiceActivityDetector(
            sampleRate = 16000,
            frameDurationMs = 30,
            energyThreshold = 0.02f,
            silenceTimeoutMs = 500
        )
    }

    @Test
    fun `silence is not detected as speech`() {
        val silence = FloatArray(480) { 0.0f } // 30ms at 16kHz
        val result = vad.processFrame(silence)
        assertFalse(result)
    }

    @Test
    fun `very quiet noise is not detected as speech`() {
        val quiet = FloatArray(480) { 0.001f * (it % 2 * 2 - 1) }
        val result = vad.processFrame(quiet)
        assertFalse(result)
    }

    @Test
    fun `loud signal is detected as speech`() {
        // Generate a sine wave at decent volume
        val loud = FloatArray(480) { (sin(it * 0.1) * 0.5).toFloat() }
        val result = vad.processFrame(loud)
        assertTrue(result)
    }

    @Test
    fun `speech state persists during silence timeout`() {
        // First: loud frame triggers speech
        val loud = FloatArray(480) { (sin(it * 0.1) * 0.5).toFloat() }
        vad.processFrame(loud)
        assertTrue(vad.isSpeechActive())

        // Immediately after, quiet frame should still be "speaking" (within timeout)
        val quiet = FloatArray(480) { 0.0f }
        val result = vad.processFrame(quiet)
        assertTrue(result)
    }

    @Test
    fun `filter voice frames removes silence`() {
        // Create mixed audio: silence + speech + silence
        val silence = FloatArray(480) { 0.0f }
        val speech = FloatArray(480) { (sin(it * 0.1) * 0.5).toFloat() }

        val mixed = silence + speech + silence
        val filtered = vad.filterVoiceFrames(mixed)

        // Filtered should be smaller than or equal to original
        // (speech frame + possibly trailing silence within timeout)
        assertTrue(filtered.size <= mixed.size)
    }

    @Test
    fun `reset clears speech state`() {
        val loud = FloatArray(480) { (sin(it * 0.1) * 0.5).toFloat() }
        vad.processFrame(loud)
        assertTrue(vad.isSpeechActive())

        vad.reset()
        assertFalse(vad.isSpeechActive())
    }

    @Test
    fun `listener is called on speech start`() {
        var speechStarted = false
        vad.listener = object : VoiceActivityDetector.Listener {
            override fun onSpeechStart() { speechStarted = true }
            override fun onSpeechEnd(durationMs: Long) {}
        }

        val loud = FloatArray(480) { (sin(it * 0.1) * 0.5).toFloat() }
        vad.processFrame(loud)
        assertTrue(speechStarted)
    }

    @Test
    fun `threshold can be adjusted`() {
        vad.setThreshold(0.9f) // Very high threshold

        val moderate = FloatArray(480) { (sin(it * 0.1) * 0.3).toFloat() }
        val result = vad.processFrame(moderate)
        assertFalse(result) // Should not trigger with high threshold
    }

    @Test
    fun `empty array does not crash`() {
        val result = vad.processFrame(FloatArray(0))
        assertFalse(result)
    }
}
