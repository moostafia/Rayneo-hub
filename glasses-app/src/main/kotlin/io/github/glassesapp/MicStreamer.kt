package io.github.glassesapp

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
    // The recording thread that is the current one (null: off). A stop() followed quickly by a start() must not
    // leave the old thread recording next to the new one: the phone would get every sound twice, interleaved.
    @Volatile private var thread: Thread? = null

    val isRunning get() = thread != null

    @SuppressLint("MissingPermission")  // the activity asks for it first
    fun start() {
        if (thread != null) return
        val t = Thread({ record() }, "xrlink-mic")
        thread = t
        t.start()
    }

    fun stop() {
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun record() {
        val me = Thread.currentThread()
        val chunk = Link.AUDIO_RATE / 25 * 2  // 40 ms of 16-bit samples
        val min = AudioRecord.getMinBufferSize(Link.AUDIO_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // A recorder that was just stopped may hold the microphone a moment longer: try for a second.
        var record: AudioRecord? = null
        var tries = 0
        while (record == null && thread === me && tries++ < 10) {
            val r = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Link.AUDIO_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min, chunk * 4))
            } catch (e: Exception) { Log.w(TAG, "microphone: $e"); null }
            if (r != null && r.state == AudioRecord.STATE_INITIALIZED) record = r
            else { r?.release(); runCatching { Thread.sleep(100) } }
        }
        if (record == null) {
            if (thread === me) { Log.w(TAG, "microphone busy or not allowed"); thread = null }
            return
        }
        try {
            record.startRecording()
            Log.i(TAG, "microphone on")
            val buffer = ByteArray(chunk)
            while (thread === me) {
                val n = record.read(buffer, 0, buffer.size)
                if (n > 0) send(buffer.copyOf(n)) else if (n < 0) { Log.w(TAG, "microphone stopped: error $n"); break }
            }
        } catch (e: Exception) {
            Log.w(TAG, "microphone: $e")
        } finally {
            runCatching { record.stop() }
            record.release()
            if (thread === me) thread = null
            Log.i(TAG, "microphone off")
        }
    }

    private companion object { const val TAG = "XrPhone" }
}
