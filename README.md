# Flow — on-device voice keyboard (Wispr Flow clone)

An Android input method (IME) that does **fully on-device** speech-to-text with
optional LLM cleanup. No cloud, no API keys, no audio leaves the phone.
Targets English + Hindi.

- **ASR:** [whisper.cpp](https://github.com/ggerganov/whisper.cpp) (v1.7.5),
  `whisper-small` Q5_1, CPU/NEON.
- **Cleanup:** [llama.cpp](https://github.com/ggerganov/llama.cpp) (b4875),
  Gemma 3 1B-it Q4_K_M — loaded lazily per request and released after, to keep
  the resident footprint low.
- Both engines are JNI bridges (`app/src/main/cpp/{whisper_jni,gemma_jni}.cpp`).

## Build

```bash
git clone --recurse-submodules https://github.com/mohitwadhwa27/flow.git
cd flow
# point the SDK at your install (or let Android Studio create local.properties):
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew assembleDebug
```

If you cloned without `--recurse-submodules`:

```bash
git submodule update --init --recursive
```

Requirements: Android SDK 34, NDK 26.1.10909125, arm64-v8a device (minSdk 26).

## Models

Downloaded on first launch (~950 MB) into the app's private storage; never
bundled in the APK or committed to git.

- whisper-small Q5_1 — `ggerganov/whisper.cpp` on HuggingFace (~190 MB)
- Gemma 3 1B-it Q4_K_M — `bartowski/google_gemma-3-1b-it-GGUF` (~806 MB)

## Pipeline

```
mic → AudioRecord (16 kHz mono) → whisper.cpp (small) → [Gemma 3 cleanup] → IME commitText()
```

Preview row lets you confirm (✓) or discard (✗) before the text is injected. A
fallback QWERTY keyboard is included. Language toggle: EN / हि / AUTO.

## Performance notes (important)

On-device whisper is **CPU-bound and very sensitive to the SoC**:

| Phone | SoC | Result |
|-------|-----|--------|
| OnePlus Nord CE 2 Lite 5G | Snapdragon 695 (2× A78) | `whisper-small` >90 s for a 3 s clip — **not usable** |
| OnePlus 13R | Snapdragon 8 Gen 3 (6 fast cores) | expected ~3–9 s — usable |

Thread count auto-adapts to the SoC's fast-core cluster (see
`detect_perf_threads()` in `whisper_jni.cpp`): ~2 threads on a Snapdragon 695,
~6 on an 8 Gen 3. For budget 2-big-core chips, switch the model to
`ggml-base-q5_1.bin` in `ModelManager.kt`.

For budget hardware, [ML Kit GenAI Speech Recognition (Basic Mode)](https://developers.google.com/ml-kit/genai)
— which runs on the DSP and supports `hi-IN` — is a better fit than CPU whisper.
