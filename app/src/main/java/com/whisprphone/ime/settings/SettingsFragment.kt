package com.whisprphone.ime.settings

import android.os.Bundle
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.preference.*
import com.whisprphone.ime.R
import com.whisprphone.ime.WhisprPhoneApplication
import com.whisprphone.ime.config.ProfileManager
import com.whisprphone.ime.model.ModelManager
import kotlinx.coroutines.launch

/**
 * Preference fragment with all user-facing settings for WhisprPhone.
 * Supports per-model download/delete, active model switching, and performance mode.
 */
class SettingsFragment : PreferenceFragmentCompat() {

    private lateinit var profileManager: ProfileManager
    private lateinit var modelManager: ModelManager

    // Map of preference keys to model filenames
    private val modelKeyToFile = mapOf(
        "model_ggml_base_en_q8_0" to "ggml-base.en-q8_0.bin",
        "model_ggml_base_en_q5_1" to "ggml-base.en-q5_1.bin",
        "model_ggml_tiny_en_q5_1" to "ggml-tiny.en-q5_1.bin"
    )

    // Display names for models
    private val modelDisplayNames = mapOf(
        "ggml-base.en-q8_0.bin" to "Base EN Q8 (78 MB)",
        "ggml-base.en-q5_1.bin" to "Base EN Q5 (57 MB)",
        "ggml-tiny.en-q5_1.bin" to "Tiny EN Q5 (31 MB)"
    )

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)

        val app = requireActivity().application as WhisprPhoneApplication
        profileManager = app.profileManager
        modelManager = app.modelManager

        setupProfilePreferences()
        setupModelPreferences()
        setupAdvancedPreferences()
    }

    private fun setupProfilePreferences() {
        // Auto mode toggle
        findPreference<SwitchPreferenceCompat>("auto_mode")?.apply {
            isChecked = profileManager.isAutoMode()
            setOnPreferenceChangeListener { _, newValue ->
                profileManager.setAutoMode(newValue as Boolean)
                if (newValue) {
                    profileManager.autoSelectProfile()
                    updateProfileSummary()
                }
                // Enable/disable manual profile selector
                findPreference<ListPreference>("performance_preset")?.isEnabled = !(newValue)
                updatePerformanceModeAvailability()
                updateModelStatuses()
                true
            }
        }

        // Performance preset selector
        findPreference<ListPreference>("performance_preset")?.apply {
            isEnabled = !profileManager.isAutoMode()
            value = profileManager.getSelectedProfileName()
            summary = "Current: ${profileManager.getSelectedProfileName().replaceFirstChar { it.uppercase() }}"

            setOnPreferenceChangeListener { pref, newValue ->
                val profileName = newValue as String
                profileManager.saveSelectedProfile(profileName)
                (pref as ListPreference).summary = "Current: ${profileName.replaceFirstChar { it.uppercase() }}"
                Toast.makeText(context, "Profile changed to ${profileName.replaceFirstChar { it.uppercase() }}", Toast.LENGTH_SHORT).show()
                updatePerformanceModeAvailability()
                updateModelStatuses()
                true
            }
        }

        // Device info summary
        findPreference<Preference>("device_info")?.apply {
            val caps = profileManager.getSavedCapabilities()
            summary = if (caps != null) {
                "${caps.cpuCores} cores • ${caps.totalRamMB}MB RAM • ${caps.abi}" +
                    (if (caps.hasVulkan) " • Vulkan" else "") +
                    (if (caps.hasNNAPI) " • NNAPI" else "")
            } else {
                "Not yet detected"
            }
        }
    }

    private fun setupModelPreferences() {
        // Active model selector
        updateActiveModelList()

        findPreference<ListPreference>("active_model")?.apply {
            setOnPreferenceChangeListener { _, newValue ->
                val modelName = newValue as String
                profileManager.setActiveModel(modelName)
                summary = modelDisplayNames[modelName] ?: modelName
                Toast.makeText(context, "Switched to ${modelDisplayNames[modelName] ?: modelName}", Toast.LENGTH_SHORT).show()
                true
            }
        }

        // Per-model download/delete rows
        for ((key, modelFile) in modelKeyToFile) {
            findPreference<Preference>(key)?.apply {
                updateSingleModelStatus(this, modelFile)

                setOnPreferenceClickListener {
                    if (modelManager.isModelAvailable(modelFile)) {
                        // Delete the model
                        modelManager.deleteModel(modelFile)
                        Toast.makeText(context, "Deleted ${modelDisplayNames[modelFile]}", Toast.LENGTH_SHORT).show()
                        updateSingleModelStatus(this, modelFile)
                        updateActiveModelList()
                        updateStorageInfo()
                    } else {
                        // Download the model
                        val url = profileManager.getModelUrl(modelFile)
                        if (url != null) {
                            lifecycleScope.launch {
                                summary = "Downloading… 0%"
                                isEnabled = false
                                val success = modelManager.downloadModel(modelFile, url) { progress, _ ->
                                    activity?.runOnUiThread {
                                        summary = "Downloading… ${(progress * 100).toInt()}%"
                                    }
                                }
                                isEnabled = true
                                if (success) {
                                    Toast.makeText(context, "Downloaded ${modelDisplayNames[modelFile]}!", Toast.LENGTH_SHORT).show()
                                    updateSingleModelStatus(this@apply, modelFile)
                                    updateActiveModelList()
                                    // Auto-set as active if it's the first model
                                    val downloaded = modelManager.getDownloadedModels()
                                    if (downloaded.size == 1) {
                                        profileManager.setActiveModel(modelFile)
                                    }
                                } else {
                                    summary = getString(R.string.model_download_failed)
                                    Toast.makeText(context, "Download failed", Toast.LENGTH_SHORT).show()
                                }
                                updateStorageInfo()
                            }
                        } else {
                            Toast.makeText(context, "Download URL not available", Toast.LENGTH_SHORT).show()
                        }
                    }
                    true
                }
            }
        }

        // Storage info
        updateStorageInfo()
    }

    private fun setupAdvancedPreferences() {
        // Performance mode toggle
        findPreference<SwitchPreferenceCompat>("performance_mode")?.apply {
            val prefs = preferenceManager.sharedPreferences
            isChecked = prefs?.getBoolean("performance_mode", false) ?: false
            updatePerformanceModeAvailability()

            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as Boolean
                val prefs = preferenceManager.sharedPreferences ?: return@setOnPreferenceChangeListener false
                prefs.edit().putBoolean("performance_mode", enabled).apply()

                if (enabled) {
                    Toast.makeText(context, "Performance mode ON — max threads + GPU", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "Performance mode OFF — using profile defaults", Toast.LENGTH_SHORT).show()
                }
                true
            }
        }

        // Max threads slider
        findPreference<SeekBarPreference>("max_threads")?.apply {
            val profile = profileManager.getSelectedProfile()
            value = profile.threads
            max = minOf(6, Runtime.getRuntime().availableProcessors())
            min = 1
        }

        // Interim results toggle
        findPreference<SwitchPreferenceCompat>("interim_results")?.apply {
            isChecked = false
        }

        // Privacy toggle
        findPreference<SwitchPreferenceCompat>("privacy_local_only")?.apply {
            isChecked = true
        }
    }

    // --- Helper methods ---

    private fun updateSingleModelStatus(pref: Preference, modelFile: String) {
        val isDownloaded = modelManager.isModelAvailable(modelFile)
        val isRecommended = profileManager.getSelectedProfile().model == modelFile

        pref.summary = buildString {
            if (isDownloaded) {
                append(getString(R.string.model_downloaded))
            } else {
                append(getString(R.string.model_not_downloaded))
            }
            if (isRecommended) {
                append("\n")
                append(getString(R.string.model_recommended))
            }
        }
    }

    private fun updateModelStatuses() {
        for ((key, modelFile) in modelKeyToFile) {
            findPreference<Preference>(key)?.let {
                updateSingleModelStatus(it, modelFile)
            }
        }
    }

    private fun updateActiveModelList() {
        findPreference<ListPreference>("active_model")?.apply {
            val downloaded = modelManager.getDownloadedModels()
            if (downloaded.isEmpty()) {
                entries = arrayOf("No models downloaded")
                entryValues = arrayOf("")
                isEnabled = false
                summary = "Download a model first"
            } else {
                entries = downloaded.map { (name, sizeMB) ->
                    "${modelDisplayNames[name] ?: name} — ${sizeMB}MB"
                }.toTypedArray()
                entryValues = downloaded.map { it.first }.toTypedArray()
                isEnabled = true

                // Set current value
                val activeModel = profileManager.getActiveModel()
                if (activeModel != null && downloaded.any { it.first == activeModel }) {
                    value = activeModel
                    summary = modelDisplayNames[activeModel] ?: activeModel
                } else if (downloaded.isNotEmpty()) {
                    value = downloaded.first().first
                    summary = modelDisplayNames[downloaded.first().first] ?: downloaded.first().first
                }
            }
        }
    }

    private fun updatePerformanceModeAvailability() {
        findPreference<SwitchPreferenceCompat>("performance_mode")?.apply {
            val profileName = profileManager.getSelectedProfileName()
            if (profileName == "lite") {
                isEnabled = false
                isChecked = false
                summary = getString(R.string.pref_performance_mode_unavailable)
            } else {
                isEnabled = true
                summary = getString(R.string.pref_performance_mode_summary)
            }
        }
    }

    private fun updateProfileSummary() {
        findPreference<ListPreference>("performance_preset")?.apply {
            val name = profileManager.getSelectedProfileName()
            value = name
            summary = "Current: ${name.replaceFirstChar { it.uppercase() }}"
        }
    }

    private fun updateStorageInfo() {
        findPreference<Preference>("storage_info")?.apply {
            summary = "Used: ${modelManager.getTotalStorageMB()}MB"
        }
    }
}
