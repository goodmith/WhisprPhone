package com.whisprphone.ime.config

import org.json.JSONObject

/**
 * Represents a device's hardware capabilities, detected at first launch.
 */
data class DeviceCapabilities(
    val cpuCores: Int,
    val totalRamMB: Int,
    val abi: String,
    val androidApi: Int,
    val hasVulkan: Boolean,
    val hasNNAPI: Boolean
)

/**
 * Represents a performance profile configuration loaded from profiles.json.
 */
data class ProfileConfig(
    val name: String,
    val minCores: Int,
    val minRamMB: Int,
    val model: String,
    val modelSizeMB: Int,
    val backendPreference: List<String>,
    val threads: Int,
    val beamSize: Int,
    val sampleRate: Int,
    val chunkSeconds: Int
) {
    companion object {
        fun fromJson(name: String, json: JSONObject): ProfileConfig {
            val backends = mutableListOf<String>()
            val backendArray = json.getJSONArray("backend_preference")
            for (i in 0 until backendArray.length()) {
                backends.add(backendArray.getString(i))
            }

            return ProfileConfig(
                name = name,
                minCores = json.getInt("min_cores"),
                minRamMB = json.getInt("min_ram_mb"),
                model = json.getString("model"),
                modelSizeMB = json.getInt("model_size_mb"),
                backendPreference = backends,
                threads = json.getInt("threads"),
                beamSize = json.getInt("beam_size"),
                sampleRate = json.getInt("sample_rate"),
                chunkSeconds = json.getInt("chunk_seconds")
            )
        }
    }
}

/**
 * Tier classification for device capability.
 */
enum class DeviceTier {
    FLAGSHIP, HIGH, BALANCED, LITE;

    companion object {
        fun fromString(s: String): DeviceTier = when (s.lowercase()) {
            "flagship" -> FLAGSHIP
            "high" -> HIGH
            "balanced" -> BALANCED
            "lite" -> LITE
            else -> LITE
        }
    }
}

/**
 * Runtime parameters that can be adjusted during inference for fallback.
 */
data class RuntimeParams(
    var threads: Int,
    var beamSize: Int,
    var chunkSeconds: Int,
    var model: String,
    var useVulkan: Boolean
) {
    companion object {
        fun fromProfile(profile: ProfileConfig, hasVulkan: Boolean): RuntimeParams {
            return RuntimeParams(
                threads = profile.threads,
                beamSize = profile.beamSize,
                chunkSeconds = profile.chunkSeconds,
                model = profile.model,
                useVulkan = hasVulkan && profile.backendPreference.contains("vulkan")
            )
        }
    }
}
