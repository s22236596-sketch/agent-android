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
    private val pcm = ByteArrayOutputStream()

    @SuppressLint("MissingPermission")
    fun start() {
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 6400))
        check(record.state == AudioRecord.STATE_INITIALIZED) { record.release(); "Microphone available nahi hai" }
        pcm.reset()
        record.startRecording()
        running = true
        worker = thread {
            val buffer = ByteArray(3200)
            while (running && pcm.size() < 16000 * 2 * 30) {
                val n = record.read(buffer, 0, buffer.size)
                if (n <= 0) break
                pcm.write(buffer, 0, n)
                var peak = 0
                for (i in 0 until n - 1 step 2) {
                    val s = ((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xff)).toShort().toInt()
                    peak = maxOf(peak, kotlin.math.abs(s))
                }
                level.value = peak / 32768f
                elapsed.value = pcm.size() / 32L
            }
            record.stop()
            record.release()
        }
    }

    fun cancel() {
        running = false
        worker?.join()
        worker = null
        level.value = 0f
        elapsed.value = 0
    }

    fun stop(context: Context): Att {
        val duration = elapsed.value
        cancel()
        val data = pcm.toByteArray()
        require(data.isNotEmpty()) { "Kuch record nahi hua" }
        val file = File(Files.dir(context), "${UUID.randomUUID()}.wav")
        file.writeBytes(Wav.header(data.size) + data)
        return Att(file.absolutePath, "Voice note.wav", "audio/wav", Kind.AUDIO, file.length(), duration)
    }
}
