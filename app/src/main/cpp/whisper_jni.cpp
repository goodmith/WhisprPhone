#include <android/log.h>
#include <chrono>
#include <cmath>
#include <jni.h>
#include <mutex>
#include <string>
#include <vector>

#include "whisper.h"

#define LOG_TAG "WhisprJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)

// --- Global state ---
static struct whisper_context *g_ctx = nullptr;
static int g_n_threads = 1;
static bool g_use_gpu = false;
static std::string g_model_path;
static double g_last_rtf = 0.0;
static std::mutex g_mutex;

extern "C" {

/**
 * Initialize the whisper model from the given path.
 * @param modelPath  Absolute path to the .gguf/.bin model file
 * @param nThreads   Number of threads for inference
 * @param useVulkan  Whether to attempt GPU backend
 * @return true if model loaded successfully
 */
JNIEXPORT jboolean JNICALL
Java_com_whisprphone_ime_engine_WhisperEngine_nativeInitModel(
    JNIEnv *env, jobject /* this */, jstring modelPath, jint nThreads,
    jboolean useVulkan) {
  std::lock_guard<std::mutex> lock(g_mutex);

  // Release any previously loaded model
  if (g_ctx) {
    whisper_free(g_ctx);
    g_ctx = nullptr;
  }

  const char *path = env->GetStringUTFChars(modelPath, nullptr);
  g_model_path = std::string(path);
  env->ReleaseStringUTFChars(modelPath, path);

  g_n_threads = nThreads;
  g_use_gpu = useVulkan;

  LOGI("Initializing model: %s (threads=%d, gpu=%d)", g_model_path.c_str(),
       g_n_threads, g_use_gpu);

  struct whisper_context_params cparams = whisper_context_default_params();
  cparams.use_gpu = g_use_gpu;

  g_ctx = whisper_init_from_file_with_params(g_model_path.c_str(), cparams);

  if (!g_ctx) {
    LOGE("Failed to initialize model from: %s", g_model_path.c_str());

    // If GPU was requested and failed, try CPU fallback
    if (g_use_gpu) {
      LOGI("GPU init failed, retrying with CPU only...");
      cparams.use_gpu = false;
      g_use_gpu = false;
      g_ctx = whisper_init_from_file_with_params(g_model_path.c_str(), cparams);
      if (!g_ctx) {
        LOGE("CPU fallback also failed");
        return JNI_FALSE;
      }
      LOGI("Model initialized successfully with CPU fallback");
      return JNI_TRUE;
    }
    return JNI_FALSE;
  }

  LOGI("Model initialized successfully (gpu=%d)", g_use_gpu);
  return JNI_TRUE;
}

/**
 * Transcribe audio samples.
 * @param audioData  Float array of PCM samples normalized to [-1.0, 1.0]
 * @param sampleRate Sample rate (should be 16000)
 * @param beamSize   Beam search size
 * @return Transcribed text string
 */
JNIEXPORT jstring JNICALL
Java_com_whisprphone_ime_engine_WhisperEngine_nativeTranscribe(
    JNIEnv *env, jobject /* this */, jfloatArray audioData, jint sampleRate,
    jint beamSize) {
  std::lock_guard<std::mutex> lock(g_mutex);

  if (!g_ctx) {
    LOGE("Model not loaded!");
    return env->NewStringUTF("");
  }

  jsize numSamples = env->GetArrayLength(audioData);
  float *samples = env->GetFloatArrayElements(audioData, nullptr);

  float audioLengthSeconds =
      static_cast<float>(numSamples) / static_cast<float>(sampleRate);
  LOGD("Transcribing %.2fs audio (%d samples, sr=%d, beam=%d)",
       audioLengthSeconds, numSamples, sampleRate, beamSize);

  auto startTime = std::chrono::high_resolution_clock::now();

  // Set up whisper parameters
  struct whisper_full_params wparams;
  if (beamSize > 1) {
    wparams = whisper_full_default_params(WHISPER_SAMPLING_BEAM_SEARCH);
    wparams.beam_search.beam_size = beamSize;
  } else {
    wparams = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wparams.greedy.best_of = 1;
  }

  wparams.n_threads = g_n_threads;
  wparams.no_timestamps = true;  // Faster — no timestamp tokens for IME
  wparams.single_segment = true; // Force single segment for typing
  wparams.print_special = false;
  wparams.print_progress = false;
  wparams.print_realtime = false;
  wparams.print_timestamps = false;
  wparams.language = "en";
  wparams.translate = false;
  wparams.suppress_blank = true;
  wparams.suppress_nst = true;

  // Run inference
  int ret = whisper_full(g_ctx, wparams, samples, numSamples);

  std::string result;
  if (ret == 0) {
    int n_segments = whisper_full_n_segments(g_ctx);
    for (int i = 0; i < n_segments; i++) {
      const char *text = whisper_full_get_segment_text(g_ctx, i);
      if (text) {
        result += text;
      }
    }
  } else {
    LOGE("whisper_full() failed with code: %d", ret);
  }

  auto endTime = std::chrono::high_resolution_clock::now();
  double inferenceTime =
      std::chrono::duration<double>(endTime - startTime).count();
  g_last_rtf =
      (audioLengthSeconds > 0) ? (inferenceTime / audioLengthSeconds) : 0.0;

  LOGD("Inference done in %.3fs, RTF=%.3f, segments=%d, text=\"%s\"",
       inferenceTime, g_last_rtf,
       (ret == 0) ? whisper_full_n_segments(g_ctx) : 0,
       result.substr(0, 80).c_str());

  env->ReleaseFloatArrayElements(audioData, samples, JNI_ABORT);
  return env->NewStringUTF(result.c_str());
}

/**
 * Release the loaded model and free memory.
 */
JNIEXPORT void JNICALL
Java_com_whisprphone_ime_engine_WhisperEngine_nativeRelease(JNIEnv *env,
                                                            jobject /* this */
) {
  std::lock_guard<std::mutex> lock(g_mutex);

  LOGI("Releasing model");

  if (g_ctx) {
    whisper_free(g_ctx);
    g_ctx = nullptr;
  }

  g_model_path.clear();
  g_last_rtf = 0.0;

  LOGI("Model released");
}

/**
 * Get the real-time factor of the last inference.
 * RTF < 1.0 means faster than real-time.
 */
JNIEXPORT jdouble JNICALL
Java_com_whisprphone_ime_engine_WhisperEngine_nativeGetRTF(JNIEnv *env,
                                                           jobject /* this */
) {
  return g_last_rtf;
}

/**
 * Check if a model is currently loaded.
 */
JNIEXPORT jboolean JNICALL
Java_com_whisprphone_ime_engine_WhisperEngine_nativeIsModelLoaded(
    JNIEnv *env, jobject /* this */
) {
  return (g_ctx != nullptr) ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
