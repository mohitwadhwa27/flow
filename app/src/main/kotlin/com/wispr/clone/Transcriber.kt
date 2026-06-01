package com.wispr.clone

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Whisper is loaded once and kept resident (~600 MB).
 * Gemma is loaded lazily per cleanup call and released immediately after — on
 * 6 GB phones, keeping both resident pushes Android into swap and slows
 * whisper inference by 3-4x. Trade: ~5s gemma load latency per cleanup call.
 */
class Transcriber(context: Context) {

    private val models = ModelManager(context)
    @Volatile private var whisperLoaded = false
    private val whisperLoadMutex = Mutex()
    private val gemmaMutex = Mutex()

    /** True iff the gemma model file is on disk (UI uses this to show "Polishing"). */
    fun gemmaAvailable(): Boolean = models.gemmaPresent()

    /** Load whisper once. Returns false only if the whisper model file is missing. */
    suspend fun ensureLoaded(): Boolean = whisperLoadMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!models.whisperPresent()) return@withContext false
            if (!whisperLoaded) {
                WhisperBridge.load(models.whisperFile().absolutePath)
                whisperLoaded = true
            }
            true
        }
    }

    /** Step 1: whisper transcribe. */
    suspend fun transcribe(samples: FloatArray, language: String): String =
        withContext(Dispatchers.Default) {
            WhisperBridge.transcribe(samples, language = language)
        }

    /**
     * Step 2: optional gemma cleanup. Loads + runs + releases. Falls back to
     * returning [raw] unchanged if gemma model file is missing or the load /
     * generate path errors out.
     */
    suspend fun polish(raw: String): String = gemmaMutex.withLock {
        withContext(Dispatchers.Default) {
            if (raw.isBlank() || !models.gemmaPresent()) return@withContext raw
            runCatching {
                GemmaBridge.load(models.gemmaFile().absolutePath)
                try {
                    GemmaBridge.clean(raw)
                } finally {
                    GemmaBridge.release()
                }
            }.getOrDefault(raw)
        }
    }
}
