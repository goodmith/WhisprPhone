package com.whisprphone.ime.setup

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.whisprphone.ime.R
import com.whisprphone.ime.WhisprPhoneApplication
import com.whisprphone.ime.config.ProfileManager
import com.whisprphone.ime.model.ModelManager
import com.whisprphone.ime.settings.SettingsActivity
import kotlinx.coroutines.launch

/**
 * Main launcher activity. Guides setup and provides in-app model management.
 */
class SetupActivity : AppCompatActivity() {

    companion object {
        private const val PERMISSION_REQUEST_AUDIO = 100
    }

    private lateinit var profileManager: ProfileManager
    private lateinit var modelManager: ModelManager

    private lateinit var statusText: TextView
    private lateinit var profileText: TextView
    private lateinit var btnEnableIME: Button
    private lateinit var btnGrantPermission: Button
    private lateinit var modelListContainer: LinearLayout
    private lateinit var btnDone: Button
    private lateinit var btnSettings: Button

    // All available models from profiles.json
    private data class ModelInfo(
        val fileName: String,
        val displayName: String,
        val sizeMB: Int,
        val isRecommended: Boolean
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)

        val app = application as WhisprPhoneApplication
        profileManager = app.profileManager
        modelManager = app.modelManager

        statusText = findViewById(R.id.tv_setup_status)
        profileText = findViewById(R.id.tv_profile_info)
        btnEnableIME = findViewById(R.id.btn_enable_ime)
        btnGrantPermission = findViewById(R.id.btn_grant_permission)
        modelListContainer = findViewById(R.id.model_list_container)
        btnDone = findViewById(R.id.btn_done)
        btnSettings = findViewById(R.id.btn_settings)

        // Run detection if not done
        if (!profileManager.isCapabilitiesDetected()) {
            profileManager.detectCapabilities()
        }
        val profile = profileManager.autoSelectProfile()

        profileText.text = "Detected profile: ${profile.name.replaceFirstChar { it.uppercase() }}\n" +
            "Recommended model: ${profile.model} (${profile.modelSizeMB}MB)\n" +
            "Threads: ${profile.threads} • Beam: ${profile.beamSize}"

        btnEnableIME.setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }

        btnGrantPermission.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(
                    this, arrayOf(Manifest.permission.RECORD_AUDIO), PERMISSION_REQUEST_AUDIO
                )
            } else {
                Toast.makeText(this, "Permission already granted", Toast.LENGTH_SHORT).show()
                updateStepStates()
            }
        }

        btnDone.setOnClickListener {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
            finish()
        }

        btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        buildModelList()
        updateStepStates()
    }

    override fun onResume() {
        super.onResume()
        refreshModelRows()
        updateStepStates()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_AUDIO) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Mic permission granted!", Toast.LENGTH_SHORT).show()
            }
            updateStepStates()
        }
    }

    // --- Model Management ---

    private fun getAvailableModels(): List<ModelInfo> {
        val recommendedModel = profileManager.getSelectedProfile().model
        val modelSizes = mapOf(
            "ggml-base.en-q8_0.bin" to Pair("Base EN Q8", 78),
            "ggml-base.en-q5_1.bin" to Pair("Base EN Q5", 57),
            "ggml-tiny.en-q5_1.bin" to Pair("Tiny EN Q5", 31)
        )

        return modelSizes.map { (fileName, info) ->
            ModelInfo(
                fileName = fileName,
                displayName = info.first,
                sizeMB = info.second,
                isRecommended = fileName == recommendedModel
            )
        }
    }

    private fun buildModelList() {
        modelListContainer.removeAllViews()

        for (model in getAvailableModels()) {
            val row = LayoutInflater.from(this).inflate(R.layout.item_model_row, modelListContainer, false)
            val nameText = row.findViewById<TextView>(R.id.tv_model_name)
            val statusTextView = row.findViewById<TextView>(R.id.tv_model_status)
            val actionBtn = row.findViewById<Button>(R.id.btn_model_action)

            val label = "${model.displayName} (${model.sizeMB} MB)"
            nameText.text = if (model.isRecommended) "★ $label" else label

            row.tag = model.fileName

            updateModelRow(model, statusTextView, actionBtn)

            actionBtn.setOnClickListener {
                val isDownloaded = modelManager.isModelAvailable(model.fileName)
                if (isDownloaded) {
                    // Delete
                    modelManager.deleteModel(model.fileName)
                    Toast.makeText(this, "${model.displayName} deleted", Toast.LENGTH_SHORT).show()
                    updateModelRow(model, statusTextView, actionBtn)
                    updateStepStates()
                } else {
                    // Download
                    val url = profileManager.getModelUrl(model.fileName)
                    if (url != null) {
                        actionBtn.isEnabled = false
                        statusTextView.text = "Downloading… 0%"
                        lifecycleScope.launch {
                            val success = modelManager.downloadModel(model.fileName, url) { progress, bytes ->
                                runOnUiThread {
                                    statusTextView.text = "Downloading… ${(progress * 100).toInt()}%"
                                }
                            }
                            runOnUiThread {
                                if (success) {
                                    Toast.makeText(this@SetupActivity, "${model.displayName} downloaded!", Toast.LENGTH_SHORT).show()
                                    // Auto-set as active if first model
                                    val downloaded = modelManager.getDownloadedModels()
                                    if (downloaded.size == 1) {
                                        profileManager.setActiveModel(model.fileName)
                                    }
                                } else {
                                    Toast.makeText(this@SetupActivity, "Download failed", Toast.LENGTH_SHORT).show()
                                }
                                updateModelRow(model, statusTextView, actionBtn)
                                updateStepStates()
                            }
                        }
                    }
                }
            }

            modelListContainer.addView(row)
        }
    }

    private fun updateModelRow(model: ModelInfo, statusTextView: TextView, actionBtn: Button) {
        val isDownloaded = modelManager.isModelAvailable(model.fileName)
        if (isDownloaded) {
            val sizeMB = modelManager.getModelSizeMB(model.fileName)
            statusTextView.text = "Downloaded ✓ (${sizeMB}MB)"
            actionBtn.text = "Delete"
            actionBtn.isEnabled = true
        } else {
            statusTextView.text = if (model.isRecommended) "★ Recommended for your device" else "Not downloaded"
            actionBtn.text = "Download"
            actionBtn.isEnabled = true
        }
    }

    private fun refreshModelRows() {
        for (i in 0 until modelListContainer.childCount) {
            val row = modelListContainer.getChildAt(i)
            val fileName = row.tag as? String ?: continue
            val model = getAvailableModels().find { it.fileName == fileName } ?: continue
            val statusTextView = row.findViewById<TextView>(R.id.tv_model_status)
            val actionBtn = row.findViewById<Button>(R.id.btn_model_action)
            updateModelRow(model, statusTextView, actionBtn)
        }
    }

    // --- Step States ---

    private fun updateStepStates() {
        val hasPermission = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        // Check if ANY model is downloaded
        val hasAnyModel = modelManager.getDownloadedModels().isNotEmpty()

        btnGrantPermission.isEnabled = !hasPermission
        btnGrantPermission.text = if (hasPermission) "✓ Permission Granted" else "Grant Mic Permission"

        btnDone.isEnabled = hasPermission && hasAnyModel

        if (hasAnyModel && hasPermission) {
            statusText.text = "All set! Tap below to switch to WhisprPhone"
        } else if (hasAnyModel) {
            statusText.text = "Grant mic permission to continue"
        } else {
            statusText.text = "Download at least one model to continue"
        }
    }
}
