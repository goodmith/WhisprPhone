package com.whisprphone.ime.config

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import org.json.JSONObject
import java.io.IOException

/**
 * Manages device capability detection, profile loading, and profile selection.
 * Run capability detection on first launch and save results to SharedPreferences.
 */
class ProfileManager(private val context: Context) {

    companion object {
        private const val TAG = "ProfileManager"
        private const val PREFS_NAME = "whisprphone_prefs"
        private const val KEY_CPU_CORES = "cpu_cores"
        private const val KEY_RAM_MB = "ram_mb"
        private const val KEY_ABI = "abi"
        private const val KEY_HAS_VULKAN = "has_vulkan"
        private const val KEY_HAS_NNAPI = "has_nnapi"
        private const val KEY_ANDROID_API = "android_api"
        private const val KEY_SELECTED_PROFILE = "selected_profile"
        private const val KEY_AUTO_MODE = "auto_mode"
        private const val KEY_ACTIVE_MODEL = "active_model"
        private const val KEY_CAPABILITIES_DETECTED = "capabilities_detected"

        // Profile evaluation order (highest to lowest)
        val PROFILE_ORDER = listOf("flagship", "high", "balanced", "lite")
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var profiles: Map<String, ProfileConfig> = emptyMap()
    private var modelUrls: Map<String, String> = emptyMap()

    init {
        loadProfiles()
    }

    // --- Profile Loading ---

    /**
     * Load profiles.json from app assets.
     */
    private fun loadProfiles() {
        try {
            val json = context.assets.open("profiles.json")
                .bufferedReader()
                .use { it.readText() }
            val root = JSONObject(json)
            val profilesObj = root.getJSONObject("profiles")

            val loadedProfiles = mutableMapOf<String, ProfileConfig>()
            for (key in profilesObj.keys()) {
                loadedProfiles[key] = ProfileConfig.fromJson(key, profilesObj.getJSONObject(key))
            }
            profiles = loadedProfiles

            // Load model URLs
            if (root.has("model_urls")) {
                val urlsObj = root.getJSONObject("model_urls")
                val loadedUrls = mutableMapOf<String, String>()
                for (key in urlsObj.keys()) {
                    loadedUrls[key] = urlsObj.getString(key)
                }
                modelUrls = loadedUrls
            }

            Log.d(TAG, "Loaded ${profiles.size} profiles")
        } catch (e: IOException) {
            Log.e(TAG, "Failed to load profiles.json", e)
        }
    }

    // --- Device Capability Detection ---

    /**
     * Detect device capabilities and save to SharedPreferences.
     * Should be called on first launch in a background thread.
     */
    fun detectCapabilities(): DeviceCapabilities {
        val cpuCores = Runtime.getRuntime().availableProcessors()

        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)
        val totalRamMB = (memInfo.totalMem / (1024 * 1024)).toInt()

        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
        val androidApi = Build.VERSION.SDK_INT

        val hasVulkan = context.packageManager.let { pm ->
            pm.hasSystemFeature("android.hardware.vulkan.level") ||
                pm.hasSystemFeature("android.hardware.vulkan.compute")
        }

        val hasNNAPI = androidApi >= Build.VERSION_CODES.P // API 28+

        val capabilities = DeviceCapabilities(
            cpuCores = cpuCores,
            totalRamMB = totalRamMB,
            abi = abi,
            androidApi = androidApi,
            hasVulkan = hasVulkan,
            hasNNAPI = hasNNAPI
        )

        // Save to prefs
        prefs.edit().apply {
            putInt(KEY_CPU_CORES, cpuCores)
            putInt(KEY_RAM_MB, totalRamMB)
            putString(KEY_ABI, abi)
            putInt(KEY_ANDROID_API, androidApi)
            putBoolean(KEY_HAS_VULKAN, hasVulkan)
            putBoolean(KEY_HAS_NNAPI, hasNNAPI)
            putBoolean(KEY_CAPABILITIES_DETECTED, true)
            apply()
        }

        Log.d(TAG, "Detected: cores=$cpuCores, ram=${totalRamMB}MB, abi=$abi, " +
                "vulkan=$hasVulkan, nnapi=$hasNNAPI")

        return capabilities
    }

    /**
     * Load previously saved capabilities from SharedPreferences.
     */
    fun getSavedCapabilities(): DeviceCapabilities? {
        if (!prefs.getBoolean(KEY_CAPABILITIES_DETECTED, false)) return null
        return DeviceCapabilities(
            cpuCores = prefs.getInt(KEY_CPU_CORES, 0),
            totalRamMB = prefs.getInt(KEY_RAM_MB, 0),
            abi = prefs.getString(KEY_ABI, "unknown") ?: "unknown",
            androidApi = prefs.getInt(KEY_ANDROID_API, 0),
            hasVulkan = prefs.getBoolean(KEY_HAS_VULKAN, false),
            hasNNAPI = prefs.getBoolean(KEY_HAS_NNAPI, false)
        )
    }

    // --- Profile Selection ---

    /**
     * Pick the highest qualifying profile for the given device capabilities.
     * Evaluates profiles in order: flagship → high → balanced → lite.
     */
    fun pickProfile(capabilities: DeviceCapabilities): ProfileConfig {
        return pickProfile(capabilities.cpuCores, capabilities.totalRamMB, capabilities.hasVulkan)
    }

    /**
     * Pick the highest qualifying profile based on raw device specs.
     */
    fun pickProfile(cpuCores: Int, ramMB: Int, hasVulkan: Boolean): ProfileConfig {
        for (key in PROFILE_ORDER) {
            val profile = profiles[key] ?: continue
            if (cpuCores >= profile.minCores && ramMB >= profile.minRamMB) {
                Log.d(TAG, "Selected profile: $key (cores=$cpuCores >= ${profile.minCores}, " +
                        "ram=$ramMB >= ${profile.minRamMB})")
                return profile
            }
        }
        // Fallback to lite
        return profiles["lite"] ?: ProfileConfig(
            name = "lite",
            minCores = 2,
            minRamMB = 1500,
            model = "ggml-tiny.en-q5_1.bin",
            modelSizeMB = 31,
            backendPreference = listOf("cpu"),
            threads = 1,
            beamSize = 1,
            sampleRate = 16000,
            chunkSeconds = 10
        )
    }

    /**
     * Auto-detect capabilities and select best profile. Saves selection to prefs.
     */
    fun autoSelectProfile(): ProfileConfig {
        val capabilities = getSavedCapabilities() ?: detectCapabilities()
        val profile = pickProfile(capabilities)
        saveSelectedProfile(profile.name)
        return profile
    }

    // --- Profile Persistence ---

    fun saveSelectedProfile(profileName: String) {
        prefs.edit().putString(KEY_SELECTED_PROFILE, profileName).apply()
    }

    fun getSelectedProfileName(): String {
        return prefs.getString(KEY_SELECTED_PROFILE, null) ?: "lite"
    }

    fun getSelectedProfile(): ProfileConfig {
        val name = getSelectedProfileName()
        return profiles[name] ?: pickProfile(
            getSavedCapabilities() ?: detectCapabilities()
        )
    }

    fun getProfileByName(name: String): ProfileConfig? = profiles[name]

    fun getAllProfiles(): Map<String, ProfileConfig> = profiles

    fun getModelUrl(modelName: String): String? = modelUrls[modelName]

    // --- Auto Mode ---

    fun isAutoMode(): Boolean = prefs.getBoolean(KEY_AUTO_MODE, true)

    fun setAutoMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_MODE, enabled).apply()
    }

    fun isCapabilitiesDetected(): Boolean =
        prefs.getBoolean(KEY_CAPABILITIES_DETECTED, false)

    // --- Active Model Override ---

    /**
     * Set the user's chosen active model (overrides profile default).
     */
    fun setActiveModel(modelName: String) {
        prefs.edit().putString(KEY_ACTIVE_MODEL, modelName).apply()
    }

    /**
     * Get the user's chosen active model, or null to use profile default.
     */
    fun getActiveModel(): String? {
        return prefs.getString(KEY_ACTIVE_MODEL, null)
    }

    /**
     * Get the model to actually use: user override if set and available, else profile default.
     */
    fun getEffectiveModel(): String {
        return getActiveModel() ?: getSelectedProfile().model
    }
}
