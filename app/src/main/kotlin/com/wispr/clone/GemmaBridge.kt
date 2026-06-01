package com.wispr.clone

object GemmaBridge {

    init { System.loadLibrary("wispr_native") }

    @Volatile private var ctx: Long = 0L

    private const val SYSTEM_PROMPT =
        "You clean up dictated text. Fix punctuation and capitalization. " +
            "Remove filler words (um, uh, like, hmm, मतलब, यानी). " +
            "Preserve the speaker's exact meaning, language, and code-mixing. " +
            "Do not add or invent content. Return only the cleaned text."

    fun load(modelPath: String) {
        if (ctx != 0L) return
        ctx = nativeInit(modelPath, /* nCtx = */ 1024, /* nThreads = */ 4)
        if (ctx == 0L) error("gemma_init failed for $modelPath")
    }

    fun clean(rawTranscript: String): String {
        require(ctx != 0L) { "Gemma not loaded" }
        val prompt = buildString {
            append("<start_of_turn>user\n")
            append(SYSTEM_PROMPT)
            append("\n\nInput:\n")
            append(rawTranscript)
            append("<end_of_turn>\n<start_of_turn>model\n")
        }
        return nativeGenerate(ctx, prompt, /* maxTokens = */ 256).trim()
    }

    fun release() {
        if (ctx != 0L) {
            nativeRelease(ctx)
            ctx = 0L
        }
    }

    private external fun nativeInit(modelPath: String, nCtx: Int, nThreads: Int): Long
    private external fun nativeGenerate(ctx: Long, prompt: String, maxTokens: Int): String
    private external fun nativeRelease(ctx: Long)
}
