<p align="center">
  <h1 align="center">WhisprPhone</h1>
  <p align="center">
    <b>Private, On-Device Voice Transcription Keyboard for Android</b>
  </p>
  <p align="center">
    A custom Android IME leveraging <a href="https://github.com/ggerganov/whisper.cpp">whisper.cpp</a> to provide high-accuracy, <b>100% offline</b> speech-to-text — no cloud, no API keys, no data leaving your phone.
  </p>
</p>

---

## Table of Contents

- [Why WhisprPhone?](#why-whisprphone)
- [Key Features](#key-features)
- [Architecture](#architecture)
- [Device Profiles and Models](#device-profiles-and-models)
- [Install (Users)](#install)
  - [Download APK](#download-the-apk)
  - [Enable the Keyboard](#enable-the-keyboard)
- [Build from Source (Developers)](#build-from-source)
- [Usage](#usage)
- [Performance and Testing](#performance-and-testing)
- [Permissions](#permissions)
- [Roadmap](#roadmap)
- [Acknowledgments](#acknowledgments)
- [License](#license)

---

## Why WhisprPhone?

Voice-to-text has gotten *really* good. The accuracy of modern speech models like OpenAI's Whisper is impressive — it genuinely works. But here's the catch: almost every voice keyboard on the market ships your audio to the cloud for processing. Your private conversations, your health queries, your passwords dictated to a login field — all of it hits someone else's server.

That felt wrong. **We all carry powerful computers in our pockets** — modern smartphones have multi-core CPUs, gigabytes of RAM, and even dedicated GPUs. Why not use them?

WhisprPhone was built with one core belief: **your voice should never leave your device.** It runs the same Whisper models that power cloud services, but entirely on your phone's hardware. No internet connection needed during inference. No data collection. No third-party servers. Just you and your phone.

The transcription accuracy is genuinely good — thanks to the quantized Whisper models created by the whisper.cpp community. On a Snapdragon 8 Gen 3 device, the results are fast and accurate enough for everyday use.

---

## Key Features

| Feature | Description |
|---------|-------------|
| **Privacy-First** | No audio data ever leaves your device. Zero network calls during inference. |
| **Whisper Engine** | Powered by OpenAI's Whisper models (tiny/base, quantized for mobile). |
| **Low-Latency** | Real-time transcription via C++ JNI bridge with hardware-adaptive threading. |
| **Adaptive Profiles** | Auto-detects device capabilities (cores, RAM, GPU) and selects the optimal model and thread configuration. |
| **Voice Activity Detection** | Only processes audio when you're actually speaking — saves battery and improves accuracy. |
| **Model Management** | Download, delete, and switch between models directly in the app. |
| **Push-to-Talk** | Tap mic to record, tap "Process" to transcribe. No accidental triggers. |
| **Performance Toggle** | Push your hardware harder on flagship devices for faster inference. |
| **Vulkan GPU Support** | Codebase is wired for Vulkan GPU acceleration (see [note below](#vulkan-gpu-status)). |
| **Open Source** | Built on top of the whisper.cpp project. MIT licensed. |

---

## Architecture

WhisprPhone is a three-layer system connecting Android's Input Method Framework to the native Whisper inference engine:

```
+-----------------------------------------------------------+
|                      Android OS                           |
|  +-----------------------------------------------------+ |
|  |            Input Method Framework                    | |
|  +------------------------+----------------------------+  |
|                           |                               |
|  +------------------------v----------------------------+  |
|  |          WhisprIMEService (Kotlin)                  |  |
|  |  +--------------+ +---------------+ +------------+ |  |
|  |  | AudioCapture | | ProfileManager| | ModelManager| |  |
|  |  |   Manager    | |               | |  (OTA DL)  | |  |
|  |  +------+-------+ +---------------+ +------------+ |  |
|  |         |                                           |  |
|  |  +------v-------+                                   |  |
|  |  |     VAD      |  Voice Activity Detection         |  |
|  |  +------+-------+                                   |  |
|  +---------+-------------------------------------------+  |
|            |  PCM Float Samples                           |
|  +---------v-------------------------------------------+  |
|  |          JNI Bridge (whisper_jni.cpp)                |  |
|  +---------+-------------------------------------------+  |
|            |                                              |
|  +---------v-------------------------------------------+  |
|  |          whisper.cpp (C/C++)                         |  |
|  |          [Git Submodule -> ggerganov/whisper.cpp]    |  |
|  +----------------------------------------------------- + |
+-----------------------------------------------------------+
```

| Layer | Technology | Role |
|-------|-----------|------|
| **Frontend** | Kotlin / Android InputMethodService | Captures mic audio, renders keyboard UI, commits text to apps |
| **Bridge** | C++ / JNI (`whisper_jni.cpp`) | Passes PCM float buffers from Java to the native engine, returns transcribed text |
| **Engine** | whisper.cpp (Git Submodule) | Runs Whisper inference on-device using GGML quantized models |

---

## Device Profiles and Models

WhisprPhone automatically detects your device's hardware (CPU cores, RAM, Vulkan support) and assigns one of four profiles. These profiles are defined in [`profiles.json`](app/src/main/assets/profiles.json):

| Profile | Cores | RAM | Default Model | Model Size | Threads | Beam Size |
|---------|-------|-----|---------------|------------|---------|-----------|
| **Flagship** | 8+ | 6GB+ | `ggml-base.en-q8_0` | 78 MB | 6 | 3 |
| **High** | 6+ | 4GB+ | `ggml-base.en-q5_1` | 57 MB | 4 | 2 |
| **Balanced** | 4+ | 3GB+ | `ggml-tiny.en-q5_1` | 31 MB | 2 | 1 |
| **Lite** | 2+ | 1.5GB+ | `ggml-tiny.en-q5_1` | 31 MB | 1 | 1 |

The Flagship profile also enables Vulkan as a preferred backend when `GGML_VULKAN` is compiled in.

### Available Models

| Model | Size | Accuracy | Speed | Best For |
|-------|------|----------|-------|----------|
| `ggml-tiny.en-q5_1` | 31 MB | Good | Fastest | Budget phones, quick notes |
| `ggml-base.en-q5_1` | 57 MB | Very Good | Fast | Everyday use |
| `ggml-base.en-q8_0` | 78 MB | Very Good | Moderate | Flagship devices |
| `ggml-small-q5_1` | ~170 MB | Excellent | Slower | High accuracy needs |
| `ggml-medium.en-q5_0` | ~500 MB | Excellent | Slowest | Maximum accuracy |

Models are downloaded on-demand from [Hugging Face](https://huggingface.co/ggerganov/whisper.cpp) and verified via SHA-256 checksums. No model data is bundled in the APK.

---

### Vulkan GPU Status

The Kotlin and JNI layers are **fully wired for Vulkan GPU acceleration**:

- `ProfileManager` detects Vulkan hardware at runtime via `android.hardware.vulkan.level`
- `WhisperEngine` passes `useVulkan` to the native JNI bridge
- Automatic CPU fallback if Vulkan initialization fails

**However**, the CMake build currently has `GGML_VULKAN=OFF` ([CMakeLists.txt](app/src/main/cpp/CMakeLists.txt), line 36). The upstream `whisper.cpp` library fully supports Vulkan via GGML. To enable it, set `GGML_VULKAN=ON` in the CMake config — but note this requires the Vulkan SDK and shader compilation toolchain, which adds build complexity. This is on the roadmap for a future release.

**TL;DR**: The app-level plumbing for Vulkan is complete. The native compile flag just needs to be flipped on. Currently, all inference runs on CPU.

---

## Install

**You do not need Android Studio to use WhisprPhone.** Just grab the APK and install it.

### Download the APK

1. Go to the [**Releases**](https://github.com/goodmith/WhisprPhone/releases) page
2. Download the latest `WhisprPhone-v*.apk` file
3. Transfer it to your Android phone (or download directly on the phone)
4. Open the APK and install it (you may need to enable "Install from unknown sources" in your phone's settings)
5. A Whisper model will be downloaded on first launch (~31-78 MB depending on your device profile)

### Enable the Keyboard

1. Go to **Settings > System > Languages & Input > On-screen keyboard**
2. Enable **WhisprPhone**
3. Switch to WhisprPhone when typing in any app

---

## Build from Source

If you want to modify or contribute to WhisprPhone, you can build it yourself.

**Prerequisites:**

- Android Studio Hedgehog (2023.1) or later
- Android SDK 34 (compileSdk)
- NDK with CMake 3.22.1+
- Git with submodule support
- Min Android Version: API 24 (Android 7.0 Nougat)

**Steps:**

1. Clone the repository with submodules:

```bash
git clone --recurse-submodules https://github.com/goodmith/WhisprPhone.git
cd WhisprPhone
```

The `--recurse-submodules` flag is **required** — it pulls the `whisper.cpp` inference engine. If you forgot it:

```bash
git submodule update --init --recursive
```

1. Open the `WhisprPhone` directory in Android Studio and let Gradle sync.
2. Select your device (must be `arm64-v8a` or `armeabi-v7a`) and click **Run**.
3. The NDK/CMake build of whisper.cpp happens automatically at compile time.

---

## Usage

1. **Tap any text field** — WhisprPhone keyboard appears
2. **Tap the mic button** — recording starts (status dot turns red)
3. **Speak clearly** — VAD detects your voice automatically
4. **Tap "Process"** — audio is transcribed and inserted as text
5. **Tap the keyboard button** — switch back to your default keyboard anytime

---

## Performance and Testing

### Current Testing Status

> **Important**: This app has been primarily tested on a **Snapdragon 8 Gen 3** device where it performs well. **Testing on other devices and chipsets is still needed.** If you try it on your phone, please open an issue with your device model and results.

### Rough Benchmarks

| Device Tier | Model | ~5s Audio Transcription Time |
|-------------|-------|------------------------------|
| Flagship (Snapdragon 8 Gen 3) | base-q8_0 | ~1.5-2.5s |
| High (Snapdragon 7xx) | base-q5_1 | ~2-3s *(estimated)* |
| Balanced (mid-range) | tiny-q5_1 | ~1-2s *(estimated)* |
| Lite (budget) | tiny-q5_1 | ~2-4s *(estimated)* |

**RTF (Real-Time Factor)**: The engine reports RTF after each transcription. An RTF of `0.5` means 5 seconds of audio is processed in 2.5 seconds.

### Accuracy

Transcription accuracy is high, thanks to the Whisper models. The quantized versions (q5, q8) maintain near-original accuracy while running efficiently on mobile hardware. English performance is particularly strong with the `.en` models.

---

## Permissions

| Permission | Why |
|-----------|-----|
| `RECORD_AUDIO` | Captures mic input for speech-to-text |
| `INTERNET` | Downloads whisper models from Hugging Face (one-time) |
| `FOREGROUND_SERVICE` | Keeps mic recording alive while the keyboard is active |
| `FOREGROUND_SERVICE_MICROPHONE` | Required for mic access in foreground services (Android 14+) |
| `VIBRATE` | Haptic feedback on button presses |
| `POST_NOTIFICATIONS` | Shows recording indicator notification |

**No audio is ever transmitted over the network.** The INTERNET permission is solely for downloading model files.

---

## Roadmap

- [ ] Enable Vulkan GPU acceleration — flip the compile flag and test on Adreno/Mali GPUs
- [ ] Broader device testing — verify on Snapdragon 7xx/6xx, MediaTek Dimensity, Samsung Exynos, Google Tensor
- [ ] UI/UX overhaul — improve the keyboard design, animations, and visual polish
- [ ] Quality of life improvements — better onboarding, smoother model management, status indicators
- [ ] Auto-punctuation and capitalization
- [ ] Multi-language support — non-English Whisper models
- [ ] Streaming / real-time transcription mode
- [ ] Custom wake word activation
- [ ] Word-level confidence highlighting
- [ ] User-trainable vocabulary / hot words

---

## Acknowledgments

This project is a wrapper and integration of [**whisper.cpp**](https://github.com/ggerganov/whisper.cpp) by [Georgi Gerganov](https://github.com/ggerganov) and its contributors. Enormous thanks to that project for making high-quality, local speech inference possible on mobile devices.

The Whisper models are originally from [OpenAI's Whisper](https://github.com/openai/whisper) research. Quantized GGML model files are hosted on [Hugging Face](https://huggingface.co/ggerganov/whisper.cpp).

---

## License

This project is licensed under the [MIT License](LICENSE).

The `whisper.cpp` submodule is also licensed under the [MIT License](https://github.com/ggerganov/whisper.cpp/blob/master/LICENSE).
