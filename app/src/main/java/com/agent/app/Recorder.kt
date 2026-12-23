package com.agent.app

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread

class Recorder {
    /** 0..1 input level, and elapsed milliseconds. */
    val level = MutableStateFlow(0f)
    val elapsed = MutableStateFlow(0L)
    @Volatile private var running = false
    private var worker: Thread? = null
    private val pcmLock = Any()
    private val pcm = ByteArrayOutputStream()

    @SuppressLint("MissingPermission")
    fun start() {
        cancel()
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 6400))
        check(record.state == AudioRecord.STATE_INITIALIZED) { record.release(); "Microphone available nahi hai" }
        synchronized(pcmLock) { pcm.reset() }
        record.startRecording()
        running = true
        worker = thread(name = "agent-recorder") {
            val buffer = ByteArray(3200)
            try {
                while (running) {
                    val size = synchronized(pcmLock) { pcm.size() }
                    if (size >= 16000 * 2 * 30) break
                    val n = record.read(buffer, 0, buffer.size)
                    if (n <= 0) break
                    val newSize = synchronized(pcmLock) {
                        pcm.write(buffer, 0, n)
                        pcm.size()
                    }
                    var peak = 0
                    for (i in 0 until n - 1 step 2) {
                        val s = ((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xff)).toShort().toInt()
                        peak = maxOf(peak, kotlin.math.abs(s))
                    }
                    level.value = (peak / 32768f).coerceIn(0f, 1f)
                    elapsed.value = newSize / 32L
                }
            } finally {
                runCatching { record.stop() }
                runCatching { record.release() }
            }
        }
    }

    fun cancel() {
        running = false
        val t = worker
        worker = null
        // Bound join wait so disposing or canceling never triggers a main-thread ANR.
        t?.let { runCatching { it.join(600) } }
        level.value = 0f
        elapsed.value = 0L
    }

    fun stop(context: Context): Att {
        val duration = elapsed.value
        cancel()
        val data = synchronized(pcmLock) { pcm.toByteArray() }
        require(data.isNotEmpty()) { "Kuch record nahi hua" }
        val file = File(Files.dir(context), "${UUID.randomUUID()}.wav")
        file.writeBytes(Wav.header(data.size) + data)
        return Att(file.absolutePath, "Voice note.wav", "audio/wav", Kind.AUDIO, file.length(), duration)
    }
}
