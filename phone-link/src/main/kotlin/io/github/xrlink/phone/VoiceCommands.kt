package io.github.xrlink.phone

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import io.github.xrlink.protocol.Link
import io.github.xrlink.protocol.VoiceGrammar
import io.github.xrlink.protocol.VoiceGrammar.Command
import java.io.IOException
import java.io.OutputStream

/**
 * Voice tapping. The glasses stream their microphone here; Android's speech recognizer listens to that stream
 * (not the phone's own mic) and [VoiceGrammar] turns what it hears into commands: "tap" shows numbered targets,
 * "seven" / "number seven" / "tap number seven" taps one, "cancel" (or 8 quiet seconds) hides them.
 *
 * Feeding our own audio to the recognizer needs Android 13+. Recognition runs in segments that restart by
 * themselves; a word said exactly at a restart can be missed, so saying it again works.
 */
class VoiceCommands(private val context: Context, private val output: Output) {
    interface Output {
        /** Numbered targets to show on the glasses (empty: hide them). */
        fun showMarks(marks: List<InputService.Mark>)
        /** Number mode on/off and what was heard, for the glasses' status line. */
        fun showVoice(numberMode: Boolean, heard: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    @Volatile private var pipe: OutputStream? = null
    private var listening = false
    private var numberMode = false
    @Volatile var running = false
        private set

    fun start() {
        if (running) return
        if (Build.VERSION.SDK_INT < 33) { Log.w(TAG, "voice tapping needs Android 13+"); return }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) { Log.w(TAG, "no speech recognizer on this phone"); return }
        running = true
        InputService.screenChanged = { if (numberMode) main.removeCallbacks(renumber).also { main.postDelayed(renumber, 350) } }
        main.post { listen() }
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        InputService.screenChanged = null
        closePipe()
        recognizer?.destroy()
        recognizer = null
        listening = false
        if (numberMode) setNumberMode(false)
    }

    /** Microphone audio from the glasses (any thread). Dropped while the recognizer is between segments. */
    fun onAudio(pcm: ByteArray) {
        val out = pipe ?: return
        try { out.write(pcm) } catch (e: IOException) { closePipe() }  // the recognizer finished this segment
    }

    // ---- recognizer ----

    private fun listen() {
        if (!running || listening) return
        val r = recognizer ?: create() ?: return
        val pair = ParcelFileDescriptor.createPipe()
        pipe = ParcelFileDescriptor.AutoCloseOutputStream(pair[1])
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pair[0])
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Link.AUDIO_RATE)
            putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(VoiceGrammar.HINTS))
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
        }
        listening = true
        runCatching { r.startListening(intent) }.onFailure { Log.w(TAG, "listen: $it"); listening = false; retry(1000) }
        runCatching { pair[0].close() }  // the recognizer has its own copy
    }

    private fun create(): SpeechRecognizer? {
        // Google's on-device recognizer when the phone has it: offline, quick, takes our audio.
        val r = runCatching {
            if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            else SpeechRecognizer.createSpeechRecognizer(context)
        }.getOrNull() ?: return null
        r.setRecognitionListener(listener)
        recognizer = r
        return r
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onPartialResults(partial: Bundle?) {
            val heard = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (heard.isNotBlank() && numberMode) output.showVoice(true, heard)
        }

        override fun onResults(results: Bundle?) {
            segmentDone()
            val options = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            // The first alternative that is a command wins ("tap tree" may also come as "tap three").
            val pick = options.firstNotNullOfOrNull { heard -> VoiceGrammar.parse(heard, numberMode)?.let { heard to it } }
            if (pick != null) run(pick.second, pick.first)
            else if (numberMode && options.isNotEmpty()) output.showVoice(true, options.first())
            retry(0)
        }

        override fun onError(error: Int) {
            segmentDone()
            // No speech / no match are normal between commands; anything else, wait a little before trying again.
            val quiet = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            if (!quiet) Log.i(TAG, "recognizer error $error")
            if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
                recognizer?.destroy(); recognizer = null
            }
            retry(if (quiet) 0 else 800)
        }
    }

    private fun segmentDone() {
        listening = false
        closePipe()
    }

    private fun retry(delayMs: Long) {
        if (!running) return
        main.postDelayed({ listen() }, delayMs)
    }

    private fun closePipe() {
        val p = pipe
        pipe = null
        runCatching { p?.close() }
    }

    // ---- commands ----

    private fun run(command: Command, heard: String) {
        Log.i(TAG, "voice: '$heard' -> $command")
        val input = InputService.instance
        when (command) {
            Command.EnterNumberMode -> setNumberMode(true)
            Command.Cancel -> setNumberMode(false)
            is Command.Tap -> {
                if (!numberMode) setNumberMode(true)  // "tap number seven" straight away: number the screen first
                val ok = input?.tapMark(command.number) == true
                output.showVoice(true, if (ok) "Tapped ${command.number}" else "No number ${command.number}")
                keepNumberMode()
            }
            Command.Back -> { input?.global(Link.GLOBAL_BACK); keepNumberMode() }
            Command.Home -> { input?.global(Link.GLOBAL_HOME); keepNumberMode() }
            Command.ScrollDown -> { input?.scroll(down = true); keepNumberMode() }
            Command.ScrollUp -> { input?.scroll(down = false); keepNumberMode() }
        }
        if (command !is Command.Tap) output.showVoice(numberMode, heard)
    }

    private fun setNumberMode(on: Boolean) {
        numberMode = on
        main.removeCallbacks(timeout)
        if (on) {
            renumber.run()
            keepNumberMode()
        } else {
            output.showMarks(emptyList())
        }
        output.showVoice(on, "")
    }

    // Number mode switches itself off after a quiet spell.
    private fun keepNumberMode() {
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, NUMBER_MODE_MS)
    }

    private val timeout = Runnable { if (numberMode) setNumberMode(false) }

    private val renumber = Runnable {
        if (!numberMode) return@Runnable
        val marks = InputService.instance?.findMarks().orEmpty()
        output.showMarks(marks)
    }

    private companion object {
        const val TAG = "XrLink"
        const val NUMBER_MODE_MS = 8_000L
    }
}
