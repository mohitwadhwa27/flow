package com.wispr.clone

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

class ModelManager(private val context: Context) {

    data class ModelSpec(val name: String, val url: String, val fileName: String, val sizeBytes: Long)

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .build()
    }

    // whisper-small: best accuracy of the tractable sizes. Viable on flagship
    // SoCs (e.g. OnePlus 13R / Snapdragon 8 Gen 3) where the CPU has ~6 fast
    // cores. NOTE: too slow on budget 2-big-core chips like the SD695 (>90s/clip);
    // for those, switch back to ggml-base-q5_1.bin (~57 MB).
    val whisper = ModelSpec(
        name = "whisper-small (Q5_1)",
        url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin",
        fileName = "ggml-small-q5_1.bin",
        sizeBytes = 190_085_487L
    )

    val gemma = ModelSpec(
        name = "gemma-3-1b-it (Q4_K_M)",
        url = "https://huggingface.co/bartowski/google_gemma-3-1b-it-GGUF/resolve/main/google_gemma-3-1b-it-Q4_K_M.gguf",
        fileName = "google_gemma-3-1b-it-Q4_K_M.gguf",
        sizeBytes = 806_058_496L
    )

    private val modelsDir: File by lazy {
        File(context.filesDir, "models").apply { mkdirs() }
    }

    fun whisperFile(): File = File(modelsDir, whisper.fileName)
    fun gemmaFile(): File = File(modelsDir, gemma.fileName)

    fun whisperPresent(): Boolean = whisperFile().exists() && whisperFile().length() > 0
    fun gemmaPresent(): Boolean = gemmaFile().exists() && gemmaFile().length() > 0
    fun allModelsPresent(): Boolean = whisperPresent() && gemmaPresent()

    /**
     * Downloads whisper (always required) and optionally gemma. When [includeGemma]
     * is false the cleanup pass falls back to passthrough (whisper output goes
     * straight to preview, with filler words / no punctuation polish).
     */
    suspend fun ensureModels(
        includeGemma: Boolean = true,
        onProgress: (Int, String) -> Unit
    ) = withContext(Dispatchers.IO) {
        if (!whisperFile().exists()) {
            download(whisper, whisperFile()) { p ->
                onProgress(p, "Downloading ${whisper.name} ($p%)")
            }
        }
        if (includeGemma && !gemmaFile().exists()) {
            download(gemma, gemmaFile()) { p ->
                onProgress(p, "Downloading ${gemma.name} ($p%)")
            }
        }
        onProgress(100, "Done.")
    }

    /**
     * Downloads to `target.name + ".part"` and atomically renames on success.
     * Always starts fresh — deletes any prior partial file. Validates size against
     * Content-Length when the server provides it.
     */
    private fun download(spec: ModelSpec, target: File, onPct: (Int) -> Unit) {
        val tmp = File(target.parentFile, target.name + ".part")
        if (tmp.exists() && !tmp.delete()) error("Could not remove stale ${tmp.name}")

        val request = Request.Builder().url(spec.url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code} for ${spec.url}")
            val body = response.body ?: error("Empty body for ${spec.url}")
            val expected = body.contentLength()
            val totalForProgress = if (expected > 0) expected else spec.sizeBytes

            var written = 0L
            tmp.outputStream().use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var read: Int
                    var lastPct = -1
                    while (input.read(buf).also { read = it } != -1) {
                        out.write(buf, 0, read)
                        written += read
                        val pct = ((written * 100L) / totalForProgress).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            onPct(pct); lastPct = pct
                        }
                    }
                }
            }

            // Validate. Reject truncated downloads instead of renaming corrupt bytes
            // into place (the bug that bit us: the connection dropped silently and we
            // ended up with a partial file that whisper can't load).
            if (expected > 0 && written != expected) {
                tmp.delete()
                error("Truncated download for ${spec.name}: got $written bytes, expected $expected")
            }
            if (expected <= 0 && written < spec.sizeBytes / 2) {
                tmp.delete()
                error("Suspiciously small download for ${spec.name}: $written bytes (expected ~${spec.sizeBytes})")
            }

            if (!tmp.renameTo(target)) error("Could not rename ${tmp.name} to ${target.name}")
        }
    }
}
