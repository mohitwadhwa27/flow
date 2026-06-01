package com.wispr.clone

import android.content.Context
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class VoiceKeyboardService : InputMethodService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val recorder = Recorder()
    private lateinit var transcriber: Transcriber

    // UI refs
    private lateinit var status: TextView
    private lateinit var previewText: TextView
    private lateinit var btnCommit: Button
    private lateinit var btnDiscard: Button
    private lateinit var mic: Button
    private lateinit var btnLang: Button

    private var inflightJob: Job? = null
    private var pendingTranscript: String? = null
    private var currentLang: Settings.Lang = Settings.Lang.EN
    @Volatile private var modelsReady: Boolean = false

    override fun onCreate() {
        super.onCreate()
        transcriber = Transcriber(applicationContext)
        currentLang = Settings.getLang(applicationContext)
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // Preload models when the keyboard becomes visible so the first mic
        // press is responsive instead of blocking on a ~10s gemma load.
        if (!modelsReady) {
            status.text = getString(R.string.status_loading)
            mic.isEnabled = false
            scope.launch {
                val ok = runCatching { transcriber.ensureLoaded() }
                    .getOrElse { err ->
                        status.text = "Model load failed: ${err.message}"
                        return@launch
                    }
                modelsReady = ok
                mic.isEnabled = ok
                status.text = if (ok) getString(R.string.status_idle)
                              else getString(R.string.status_model_missing)
            }
        }
    }

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#11151B"))
            setPadding(dp(12), dp(8), dp(12), dp(10))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        status = TextView(this).apply {
            text = getString(R.string.status_idle)
            setTextColor(Color.parseColor("#8FA0BA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(6))
        }
        root.addView(status)

        root.addView(buildPreviewRow())
        root.addView(buildMicButton())
        root.addView(buildQwerty())

        return root
    }

    private fun buildPreviewRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1A222D"))
            setPadding(dp(12), dp(10), dp(8), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2); bottomMargin = dp(6) }
        }

        previewText = TextView(this).apply {
            text = getString(R.string.preview_empty)
            setTextColor(Color.parseColor("#5E6F88"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            maxLines = 3
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(previewText)

        btnDiscard = Button(this).apply {
            text = getString(R.string.preview_discard)
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setBackgroundColor(Color.parseColor("#3A2A2A"))
            setTextColor(Color.parseColor("#FFB4B4"))
            stateListAnimator = null
            isEnabled = false
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(40)).apply {
                marginStart = dp(4)
            }
            setOnClickListener { discardPreview() }
        }
        row.addView(btnDiscard)

        btnCommit = Button(this).apply {
            text = getString(R.string.preview_commit)
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setBackgroundColor(Color.parseColor("#1F4030"))
            setTextColor(Color.parseColor("#B4FFC8"))
            stateListAnimator = null
            isEnabled = false
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(40)).apply {
                marginStart = dp(4)
            }
            setOnClickListener { commitPreview() }
        }
        row.addView(btnCommit)

        return row
    }

    private fun buildMicButton(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64)
            ).apply { bottomMargin = dp(8) }
        }

        btnLang = Button(this).apply {
            text = currentLang.label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setBackgroundColor(Color.parseColor("#2A3340"))
            setTextColor(Color.parseColor("#E6ECF5"))
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.MATCH_PARENT)
                .apply { marginEnd = dp(8) }
            setOnClickListener {
                currentLang = currentLang.next()
                Settings.setLang(applicationContext, currentLang)
                text = currentLang.label
            }
        }
        row.addView(btnLang)

        mic = Button(this).apply {
            text = getString(R.string.mic_button_label)
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setBackgroundColor(Color.parseColor("#5B7CFA"))
            setTextColor(Color.WHITE)
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        mic.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { startRecording(); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { stopAndTranscribe(); true }
                else -> false
            }
        }
        row.addView(mic)

        return row
    }

    private fun buildQwerty(): View =
        QwertyView(
            context = this,
            inputConn = { currentInputConnection },
            onSwitchIme = {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            },
            onAnyKeyPressed = {
                // Typing implicitly discards any pending voice transcript
                if (pendingTranscript != null) clearPreview()
            }
        )

    // ------------------------------------------------------------------ voice flow

    private fun startRecording() {
        if (!modelsReady) return  // mic should be disabled, but guard anyway
        inflightJob?.cancel()
        runCatching { recorder.start() }
            .onSuccess {
                status.text = getString(R.string.status_recording)
                mic.setBackgroundColor(Color.parseColor("#E84A5F"))
            }
            .onFailure { status.text = "Mic error: ${it.message}" }
    }

    private fun stopAndTranscribe() {
        mic.setBackgroundColor(Color.parseColor("#5B7CFA"))
        if (!recorder.isRunning()) return
        status.text = getString(R.string.status_transcribing)
        inflightJob = scope.launch {
            val samples = withContext(Dispatchers.IO) { recorder.stopAndGetSamples() }
            if (samples.isEmpty()) {
                status.text = getString(R.string.status_idle)
                return@launch
            }
            // Phase 1: whisper. Status stays on "Transcribing…" for the full duration.
            val raw = runCatching {
                transcriber.transcribe(samples, language = currentLang.code)
            }.getOrElse { "" }
            if (raw.isBlank()) {
                status.text = "No speech detected"
                return@launch
            }
            // Phase 2: optional gemma cleanup (loaded lazily, released after).
            val text = if (transcriber.gemmaAvailable()) {
                status.text = getString(R.string.status_cleaning)
                runCatching { transcriber.polish(raw) }.getOrElse { raw }
            } else raw
            showPreview(text)
            status.text = getString(R.string.status_idle)
        }
    }

    // ------------------------------------------------------------------ preview state

    private fun showPreview(text: String) {
        if (text.isBlank()) {
            clearPreview()
            return
        }
        pendingTranscript = text
        previewText.text = text
        previewText.setTextColor(Color.parseColor("#E6ECF5"))
        btnCommit.isEnabled = true
        btnDiscard.isEnabled = true
    }

    private fun commitPreview() {
        val text = pendingTranscript ?: return
        currentInputConnection?.commitText(text + " ", 1)
        clearPreview()
    }

    private fun discardPreview() {
        clearPreview()
    }

    private fun clearPreview() {
        pendingTranscript = null
        previewText.text = getString(R.string.preview_empty)
        previewText.setTextColor(Color.parseColor("#5E6F88"))
        btnCommit.isEnabled = false
        btnDiscard.isEnabled = false
    }

    override fun onDestroy() {
        scope.cancel()
        WhisperBridge.release()
        // Gemma is load-and-release-per-call; nothing persistent to free here.
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
