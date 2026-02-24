package com.whisprphone.ime.config

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for profile selection logic.
 * Verifies that the correct profile is chosen for various device specs.
 */
class ProfileSelectionTest {

    private lateinit var profiles: Map<String, ProfileConfig>

    @Before
    fun setup() {
        // Create profiles matching profiles.json
        profiles = mapOf(
            "flagship" to ProfileConfig(
                name = "flagship", minCores = 8, minRamMB = 6000,
                model = "ggml-base.en-q8_0.bin", modelSizeMB = 78,
                backendPreference = listOf("vulkan", "cpu"),
                threads = 6, beamSize = 5, sampleRate = 16000, chunkSeconds = 30
            ),
            "high" to ProfileConfig(
                name = "high", minCores = 6, minRamMB = 4000,
                model = "ggml-base.en-q5_1.bin", modelSizeMB = 57,
                backendPreference = listOf("cpu"),
                threads = 4, beamSize = 4, sampleRate = 16000, chunkSeconds = 30
            ),
            "balanced" to ProfileConfig(
                name = "balanced", minCores = 4, minRamMB = 3000,
                model = "ggml-tiny.en-q5_1.bin", modelSizeMB = 31,
                backendPreference = listOf("cpu"),
                threads = 2, beamSize = 2, sampleRate = 16000, chunkSeconds = 20
            ),
            "lite" to ProfileConfig(
                name = "lite", minCores = 2, minRamMB = 1500,
                model = "ggml-tiny.en-q5_1.bin", modelSizeMB = 31,
                backendPreference = listOf("cpu"),
                threads = 1, beamSize = 1, sampleRate = 16000, chunkSeconds = 10
            )
        )
    }

    private fun pickProfile(cpuCores: Int, ramMB: Int): ProfileConfig {
        val order = listOf("flagship", "high", "balanced", "lite")
        for (key in order) {
            val p = profiles[key]!!
            if (cpuCores >= p.minCores && ramMB >= p.minRamMB) {
                return p
            }
        }
        return profiles["lite"]!!
    }

    // --- Flagship tests ---

    @Test
    fun `flagship device gets flagship profile`() {
        val profile = pickProfile(cpuCores = 8, ramMB = 8000)
        assertEquals("flagship", profile.name)
        assertEquals("ggml-base.en-q8_0.bin", profile.model)
        assertEquals(6, profile.threads)
    }

    @Test
    fun `12 core device with 12GB RAM gets flagship`() {
        val profile = pickProfile(cpuCores = 12, ramMB = 12000)
        assertEquals("flagship", profile.name)
    }

    // --- High tests ---

    @Test
    fun `6 core 4GB device gets high profile`() {
        val profile = pickProfile(cpuCores = 6, ramMB = 4000)
        assertEquals("high", profile.name)
        assertEquals(4, profile.threads)
    }

    @Test
    fun `8 core but only 4GB RAM gets high not flagship`() {
        val profile = pickProfile(cpuCores = 8, ramMB = 4000)
        assertEquals("high", profile.name) // RAM too low for flagship
    }

    // --- Balanced tests ---

    @Test
    fun `4 core 3GB device gets balanced profile`() {
        val profile = pickProfile(cpuCores = 4, ramMB = 3000)
        assertEquals("balanced", profile.name)
        assertEquals("ggml-tiny.en-q5_1.bin", profile.model)
    }

    @Test
    fun `5 core 3500MB gets balanced`() {
        val profile = pickProfile(cpuCores = 5, ramMB = 3500)
        assertEquals("balanced", profile.name)
    }

    // --- Lite tests ---

    @Test
    fun `2 core 2GB device gets lite profile`() {
        val profile = pickProfile(cpuCores = 2, ramMB = 2000)
        assertEquals("lite", profile.name)
        assertEquals(1, profile.threads)
        assertEquals(1, profile.beamSize)
    }

    @Test
    fun `very low end device gets lite`() {
        val profile = pickProfile(cpuCores = 1, ramMB = 1000)
        assertEquals("lite", profile.name)
    }

    @Test
    fun `lite profile has smallest chunk seconds`() {
        val profile = pickProfile(cpuCores = 2, ramMB = 1500)
        assertEquals(10, profile.chunkSeconds)
    }

    // --- Edge cases ---

    @Test
    fun `exactly on flagship threshold`() {
        val profile = pickProfile(cpuCores = 8, ramMB = 6000)
        assertEquals("flagship", profile.name)
    }

    @Test
    fun `one below flagship RAM falls to high`() {
        val profile = pickProfile(cpuCores = 8, ramMB = 5999)
        assertEquals("high", profile.name)
    }

    @Test
    fun `one below high cores falls to balanced`() {
        val profile = pickProfile(cpuCores = 5, ramMB = 4000)
        assertEquals("balanced", profile.name)
    }

    // --- ProfileConfig JSON parsing ---

    @Test
    fun `ProfileConfig parses from JSON correctly`() {
        val json = JSONObject("""
            {
                "min_cores": 8,
                "min_ram_mb": 6000,
                "model": "ggml-base.en-q8_0.bin",
                "model_size_mb": 78,
                "backend_preference": ["vulkan", "cpu"],
                "threads": 6,
                "beam_size": 5,
                "sample_rate": 16000,
                "chunk_seconds": 30
            }
        """)

        val config = ProfileConfig.fromJson("flagship", json)
        assertEquals("flagship", config.name)
        assertEquals(8, config.minCores)
        assertEquals(6000, config.minRamMB)
        assertEquals("ggml-base.en-q8_0.bin", config.model)
        assertEquals(78, config.modelSizeMB)
        assertEquals(listOf("vulkan", "cpu"), config.backendPreference)
        assertEquals(6, config.threads)
        assertEquals(5, config.beamSize)
        assertEquals(16000, config.sampleRate)
        assertEquals(30, config.chunkSeconds)
    }

    // --- RuntimeParams ---

    @Test
    fun `RuntimeParams from profile with Vulkan`() {
        val profile = profiles["flagship"]!!
        val params = RuntimeParams.fromProfile(profile, hasVulkan = true)
        assertTrue(params.useVulkan)
        assertEquals(6, params.threads)
        assertEquals(5, params.beamSize)
    }

    @Test
    fun `RuntimeParams from profile without Vulkan`() {
        val profile = profiles["flagship"]!!
        val params = RuntimeParams.fromProfile(profile, hasVulkan = false)
        assertFalse(params.useVulkan)
    }

    @Test
    fun `RuntimeParams from lite profile never uses Vulkan`() {
        val profile = profiles["lite"]!!
        val params = RuntimeParams.fromProfile(profile, hasVulkan = true)
        assertFalse(params.useVulkan) // lite doesn't list vulkan in backend_preference
    }
}
