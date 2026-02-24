package com.whisprphone.ime.logging

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Development-only telemetry logger.
 * Logs inference metrics (RTF, CPU, memory) to local files.
 * Only active in debug builds — never ships to production.
 */
class DevTelemetry(private val context: Context) {

    companion object {
        private const val TAG = "DevTelemetry"
        private const val LOG_FILE = "inference_telemetry.csv"
        private const val MAX_LOG_SIZE_MB = 10
    }

    private val logFile: File by lazy {
        File(context.filesDir, LOG_FILE).also { file ->
            if (!file.exists()) {
                file.createNewFile()
                // Write CSV header
                FileWriter(file, true).use {
                    it.write("timestamp,profile,model,audio_seconds,inference_ms,rtf,free_ram_mb,cpu_cores\n")
                }
            }
        }
    }

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val isEnabled = isDebugBuild()

    /**
     * Log an inference result.
     */
    fun logInference(
        profileName: String,
        modelName: String,
        audioSeconds: Float,
        inferenceTimeMs: Long,
        rtf: Double
    ) {
        if (!isEnabled) return

        try {
            // Check log size
            if (logFile.length() > MAX_LOG_SIZE_MB * 1024 * 1024) {
                rotateLogs()
            }

            val freeRamMB = Runtime.getRuntime().let {
                (it.freeMemory() + it.maxMemory() - it.totalMemory()) / (1024 * 1024)
            }
            val cpuCores = Runtime.getRuntime().availableProcessors()

            val entry = "${dateFormat.format(Date())},$profileName,$modelName," +
                "%.2f,$inferenceTimeMs,%.3f,$freeRamMB,$cpuCores\n".format(audioSeconds, rtf)

            FileWriter(logFile, true).use { it.write(entry) }

            Log.d(TAG, "Logged: profile=$profileName, RTF=%.3f, inference=${inferenceTimeMs}ms".format(rtf))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to log telemetry", e)
        }
    }

    /**
     * Get log file path for export.
     */
    fun getLogFilePath(): String = logFile.absolutePath

    /**
     * Clear all telemetry logs.
     */
    fun clearLogs() {
        try {
            logFile.delete()
            Log.i(TAG, "Telemetry logs cleared")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear logs", e)
        }
    }

    /**
     * Flush any buffered data.
     */
    fun flush() {
        // Currently using FileWriter which auto-flushes; placeholder for future buffering
    }

    private fun rotateLogs() {
        try {
            val backupFile = File(context.filesDir, "inference_telemetry_old.csv")
            if (backupFile.exists()) backupFile.delete()
            logFile.renameTo(backupFile)
            Log.i(TAG, "Rotated telemetry logs")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to rotate logs", e)
        }
    }

    private fun isDebugBuild(): Boolean {
        return try {
            val buildConfigClass = Class.forName("${context.packageName}.BuildConfig")
            val debugField = buildConfigClass.getField("DEBUG")
            debugField.getBoolean(null)
        } catch (e: Exception) {
            // Fallback: check if debuggable
            context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        }
    }
}
