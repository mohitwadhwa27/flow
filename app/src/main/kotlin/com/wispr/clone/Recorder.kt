package com.wispr.clone

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Recorder {

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
    }

    private var record: AudioRecord? = null
    private val buffer = ArrayList<Short>(SAMPLE_RATE * 30)
    @Volatile private var running = false

    @SuppressLint("MissingPermission")
    fun start() {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
        val bufSize = maxOf(minBuf, SAMPLE_RATE * 2)
        // MIC source = raw audio with no AGC / noise suppression. VOICE_RECOGNITION
        // applies vendor DSP processing that on MIUI / Xiaomi devices can over-
        // suppress speech, leading to whisper getting an effectively-silent signal.
        val r = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE, CHANNEL, ENCODING, bufSize
        )
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            error("AudioRecord failed to initialize")
        }
        buffer.clear()
        record = r
        running = true
        r.startRecording()

        Thread {
            val chunk = ShortArray(1024)
            while (running) {
                val n = r.read(chunk, 0, chunk.size)
                if (n > 0) synchronized(buffer) {
                    for (i in 0 until n) buffer.add(chunk[i])
                }
            }
        }.start()
    }

    fun stopAndGetSamples(): FloatArray {
        running = false
        record?.let {
            try { it.stop() } catch (_: IllegalStateException) {}
            it.release()
        }
        record = null
        val pcm = synchronized(buffer) { buffer.toShortArray() }
        val floats = FloatArray(pcm.size)
        for (i in pcm.indices) floats[i] = pcm[i] / 32768f
        return floats
    }

    fun isRunning(): Boolean = running
}
