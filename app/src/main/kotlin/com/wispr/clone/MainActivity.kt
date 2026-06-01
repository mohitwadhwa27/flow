package com.wispr.clone

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.wispr.clone.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var modelManager: ModelManager

    private val micPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* result handled passively */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        modelManager = ModelManager(applicationContext)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }

        refreshDownloadState()

        binding.btnDownload.setOnClickListener {
            binding.btnDownload.isEnabled = false
            lifecycleScope.launch {
                val result = runCatching {
                    modelManager.ensureModels(includeGemma = true) { progress, label ->
                        runOnUiThread {
                            binding.downloadProgress.progress = progress
                            binding.downloadStatus.text = label
                        }
                    }
                }
                runOnUiThread {
                    result.onFailure { err ->
                        binding.downloadStatus.text = "Download failed: ${err.message}. Tap to retry."
                        binding.btnDownload.isEnabled = true
                    }
                    refreshDownloadState()
                }
            }
        }

        binding.btnEnableIme.setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }

        binding.btnSelectIme.setOnClickListener {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
    }

    private fun refreshDownloadState() {
        val ready = modelManager.whisperPresent() && modelManager.gemmaPresent()
        binding.btnDownload.isEnabled = !ready
        binding.downloadStatus.text = when {
            ready -> "All models downloaded."
            modelManager.whisperPresent() -> "Whisper ready. Gemma still needed (~770 MB)."
            else -> "Models not downloaded (~950 MB)."
        }
        binding.downloadProgress.progress = if (ready) 100 else 0
    }
}
