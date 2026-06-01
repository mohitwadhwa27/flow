package com.wispr.clone

object WhisperBridge {

    init { System.loadLibrary("wispr_native") }

    @Volatile private var ctx: Long = 0L

    fun load(modelPath: String) {
        if (ctx != 0L) return
        ctx = nativeInit(modelPath)
        if (ctx == 0L) error("whisper_init failed for $modelPath")
    }

    /**
     * Default language is English while we debug — auto-detect was returning 0
     * segments on short clips. Hindi/auto support comes back via a UI toggle.
     */
    fun transcribe(samples: FloatArray, language: String = "en"): String {
        require(ctx != 0L) { "Whisper not loaded" }
        return nativeTranscribe(ctx, samples, language)
    }

    fun release() {
        if (ctx != 0L) {
            nativeRelease(ctx)
            ctx = 0L
        }
    }

    private external fun nativeInit(modelPath: String): Long
    private external fun nativeTranscribe(ctx: Long, samples: FloatArray, language: String): String
    private external fun nativeRelease(ctx: Long)
}
