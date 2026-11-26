package io.github.xrlink.glasses

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import io.github.xrlink.protocol.Link

/**
 * Records the glasses' microphone (16 kHz mono, as speech recognizers like it) and hands it to [send] in 40 ms
 * pieces, for voice tapping on the phone. Needs the RECORD_AUDIO permission.
 */
class MicStreamer(private val send: (ByteArray) -> Unit) {
    @Volatile private var running = false
    private var thread: Thread? = null

    val isRunning get() = running

    @SuppressLint("MissingPermission")  // the activity asks for it first
    fun start() {
        if (running) return
        running = true
        thread = Thread({
            val chunk = Link.AUDIO_RATE / 25 * 2  // 40 ms of 16-bit samples
            val min = AudioRecord.getMinBufferSize(Link.AUDIO_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val record = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Link.AUDIO_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min, chunk * 4))
            } catch (e: Exception) { Log.w(TAG, "microphone: $e"); running = false; return@Thread }
            if (record.state != AudioRecord.STATE_INITIALIZED) { Log.w(TAG, "microphone busy or not allowed"); record.release(); running = false; return@Thread }
            record.startRecording()
            Log.i(TAG, "microphone on")
            val buffer = ByteArray(chunk)
            while (running) {
                val n = record.read(buffer, 0, buffer.size)
                if (n > 0) send(buffer.copyOf(n))
            }
            runCatching { record.stop() }
            record.release()
            Log.i(TAG, "microphone off")
        }, "xrlink-mic").also { it.start() }
    }

    fun stop() {
        running = false
        thread = null
    }

    private companion object { const val TAG = "XrPhone" }
}
