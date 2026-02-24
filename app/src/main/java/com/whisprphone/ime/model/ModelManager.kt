package com.whisprphone.ime.model

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Manages model file downloads, storage, checksum verification, and cleanup.
 */
class ModelManager(private val context: Context) {

    companion object {
        private const val TAG = "ModelManager"
        private const val MODELS_DIR = "models"
        private const val DOWNLOAD_SUFFIX = ".download"
    }

    private val modelsDir: File by lazy {
        File(context.filesDir, MODELS_DIR).also { it.mkdirs() }
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private var checksums: Map<String, String> = emptyMap()

    init {
        loadChecksums()
    }

    // --- Checksum loading ---

    private fun loadChecksums() {
        try {
            val json = context.assets.open("model_checksums.json")
                .bufferedReader().use { it.readText() }
            val obj = JSONObject(json)
            val map = mutableMapOf<String, String>()
            for (key in obj.keys()) {
                map[key] = obj.getString(key)
            }
            checksums = map
        } catch (e: IOException) {
            Log.e(TAG, "Failed to load model checksums", e)
        }
    }

    // --- Model existence checks ---

    /**
     * Check if a model file exists and is valid.
     */
    fun isModelAvailable(modelName: String): Boolean {
        val file = File(modelsDir, modelName)
        return file.exists() && file.length() > 0
    }

    /**
     * Get the absolute path to a model file.
     */
    fun getModelPath(modelName: String): String {
        return File(modelsDir, modelName).absolutePath
    }

    /**
     * Get the size of a downloaded model in MB.
     */
    fun getModelSizeMB(modelName: String): Long {
        val file = File(modelsDir, modelName)
        return if (file.exists()) file.length() / (1024 * 1024) else 0
    }

    // --- Download ---

    /**
     * Download a model file from URL with progress reporting.
     * Uses atomic move on completion for safety.
     *
     * @param modelName  Name of the model file
     * @param url        Download URL
     * @param onProgress Callback with progress (0.0 to 1.0) and downloaded bytes
     * @return true if download and verification succeeded
     */
    suspend fun downloadModel(
        modelName: String,
        url: String,
        onProgress: ((progress: Float, downloadedBytes: Long) -> Unit)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val targetFile = File(modelsDir, modelName)
        val tempFile = File(modelsDir, modelName + DOWNLOAD_SUFFIX)

        Log.i(TAG, "Downloading model: $modelName from $url")

        try {
            val request = Request.Builder().url(url).build()
            val response = httpClient.newCall(request).execute()

            if (!response.isSuccessful) {
                Log.e(TAG, "Download failed: HTTP ${response.code}")
                return@withContext false
            }

            val body = response.body ?: run {
                Log.e(TAG, "Empty response body")
                return@withContext false
            }

            val totalBytes = body.contentLength()
            var downloadedBytes = 0L

            body.byteStream().use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(8192)
                    var bytesRead: Int

                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        output.write(buffer, 0, bytesRead)
                        downloadedBytes += bytesRead

                        val progress = if (totalBytes > 0) {
                            downloadedBytes.toFloat() / totalBytes
                        } else 0f
                        onProgress?.invoke(progress, downloadedBytes)
                    }
                }
            }

            Log.i(TAG, "Download complete: ${downloadedBytes / (1024 * 1024)}MB")

            // Verify checksum
            val expectedChecksum = checksums[modelName]
            if (expectedChecksum != null && !expectedChecksum.startsWith("placeholder")) {
                val actualChecksum = computeSHA256(tempFile)
                if (actualChecksum != expectedChecksum) {
                    Log.e(TAG, "Checksum mismatch! Expected=$expectedChecksum, Got=$actualChecksum")
                    tempFile.delete()
                    return@withContext false
                }
                Log.i(TAG, "Checksum verified: $actualChecksum")
            } else {
                Log.w(TAG, "Skipping checksum verification (placeholder or missing)")
            }

            // Atomic move to final path
            if (targetFile.exists()) targetFile.delete()
            val moveSuccess = tempFile.renameTo(targetFile)
            if (!moveSuccess) {
                // Fallback: copy then delete
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            Log.i(TAG, "Model saved to: ${targetFile.absolutePath}")
            true

        } catch (e: Exception) {
            Log.e(TAG, "Download error", e)
            tempFile.delete()
            false
        }
    }

    // --- Checksum verification ---

    /**
     * Compute SHA-256 hash of a file.
     */
    private fun computeSHA256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // --- Cleanup ---

    /**
     * Delete a specific model file.
     */
    fun deleteModel(modelName: String): Boolean {
        val file = File(modelsDir, modelName)
        val deleted = file.delete()
        Log.i(TAG, "Delete model $modelName: $deleted")
        return deleted
    }

    /**
     * Delete all cached models.
     */
    fun deleteAllModels() {
        modelsDir.listFiles()?.forEach { it.delete() }
        Log.i(TAG, "All models deleted")
    }

    /**
     * Get list of downloaded models with their sizes.
     */
    fun getDownloadedModels(): List<Pair<String, Long>> {
        return modelsDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(DOWNLOAD_SUFFIX) }
            ?.map { it.name to it.length() / (1024 * 1024) }
            ?: emptyList()
    }

    /**
     * Get total storage used by models in MB.
     */
    fun getTotalStorageMB(): Long {
        return modelsDir.listFiles()
            ?.filter { it.isFile }
            ?.sumOf { it.length() }
            ?.div(1024 * 1024) ?: 0
    }
}
