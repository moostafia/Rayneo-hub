package io.github.phoneapp

import android.content.Context
import android.content.res.AssetManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.github.xrlink.protocol.Link
import io.github.xrlink.protocol.SpeechDecoder
import io.github.xrlink.protocol.HubWords
import io.github.xrlink.protocol.VoiceEngine
import io.github.xrlink.protocol.VoiceGrammar
import io.github.xrlink.protocol.VoiceGrammar.Command
import io.github.xrlink.protocol.VoiceWords
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Voice tapping. The glasses stream their microphone here and a speech recognizer inside this app (Vosk, with a
 * small English model that ships in the app) listens to it: "rubber duck" shows numbered targets (and hides them
 * again), "seven" / "number seven" taps one, "swipe left" / "right" / "up" / "down" swipes, "long press" goes to
 * the glasses (it needs the cursor), "cancel" (or 12 quiet seconds) hides the numbers. A Eye's words ("lock",
 * "product info", "okay", ...) are passed to the glasses, which know what the cursor is on. Nothing else does anything.
 *
 * The recognizer runs on the phone, needs no internet and no Google speech service, and only knows the command
 * words ([VoiceWords]); [VoiceEngine] decides what counts as a command. Android's own speech recognizer was used
 * here before: fed the glasses' sound instead of the phone's microphone, it heard the first "rubber duck" and
 * then nothing more.
 */
class VoiceCommands(private val context: Context, private val output: Output) {
    interface Output {
        /** Numbered targets to show on the glasses (empty: hide them). */
        fun showMarks(marks: List<InputService.Mark>)
        /** Number mode on/off and what was heard, for the glasses' status line. */
        fun showVoice(numberMode: Boolean, heard: String)
        /** A spoken action the glasses carry out at their cursor (Link.ACTION_...). */
        fun action(action: Int)
        /** A problem the wearer has to fix, shown big on the glasses. */
        fun notice(title: String, text: String)
        /** One of A Eye's words was said (AiWords): the glasses know what the cursor is on, so they act on it. */
        fun aiWord(word: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private var numberMode = false                // main thread only
    @Volatile private var numberModeNow = false   // the same, for the listening thread
    @Volatile private var thread: Thread? = null
    @Volatile var running = false
        private set

    fun start() {
        if (running) return
        running = true
        audioQueue.clear()
        audioBytes = 0
        soundProblem = "not checked yet"
        say("starting…")
        thread = Thread({ listen() }, "xrlink-voice").also { it.start() }
        main.postDelayed(audioCheck, 5000)
        InputService.screenChanged = { if (numberMode) main.removeCallbacks(renumber).also { main.postDelayed(renumber, 350) } }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
        audioQueue.clear()
        main.removeCallbacksAndMessages(null)
        InputService.screenChanged = null
        if (numberMode) setNumberMode(false)
    }

    /** Microphone audio from the glasses (any thread): 16-bit mono at [Link.AUDIO_RATE], in pieces of about 40 ms. */
    fun onAudio(pcm: ByteArray) {
        audioBytes += pcm.size
        // Handed to the listening thread: recognizing must never stall the connection's reading thread (which
        // also carries the glasses' taps). If it ever falls 3 s behind, the oldest sound is dropped.
        if (!audioQueue.offer(pcm)) { audioQueue.poll(); audioQueue.offer(pcm) }
    }

    private val audioQueue = LinkedBlockingQueue<ByteArray>(75)  // 75 x 40 ms: 3 s

    // ---- listening (its own thread) ----

    private fun listen() {
        val me = Thread.currentThread()
        val recognizer = try {
            recognizer(context)
        } catch (e: Throwable) {  // Throwable: a native library that won't load is an Error, not an Exception
            main.post { if (thread === me) output.notice("Voice can't start", "The speech recognizer in the Phone App didn't load: ${e.message ?: e.javaClass.simpleName}") }
            return
        }
        Log.i(TAG, "voice listening")
        main.post { if (thread === me) say("listening · say \"rubber duck\"") }
        val engine = VoiceEngine(Vosk(recognizer))
        try {
            while (thread === me) {
                val pcm = audioQueue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                val heard = engine.feed(pcm, pcm.size, numberModeNow) ?: continue
                main.post { if (thread === me) onHeard(heard) }
            }
        } catch (e: InterruptedException) {
            // stop()
        } catch (e: Throwable) {
            Log.e(TAG, "voice stopped", e)
            main.post { if (thread === me) output.notice("Voice stopped", "The speech recognizer in the Phone App failed: ${e.message ?: e.javaClass.simpleName}") }
        } finally {
            runCatching { recognizer.close() }
        }
    }

    private class Vosk(private val recognizer: Recognizer) : SpeechDecoder {
        override fun accept(pcm: ByteArray, length: Int): Boolean = recognizer.acceptWaveForm(pcm, length)
        override fun partial(): String = recognizer.partialResult
        override fun result(): String = recognizer.result
    }

    // ---- what was heard (main thread) ----

    private fun onHeard(heard: VoiceEngine.Heard) {
        val percent = (heard.confidence * 100).toInt()
        // The Hub's and the price list's words ("maps", "hub two", "minimize"…): the glasses know what the cursor
        // is on, so they act on them. Checked first: "hub two" would otherwise be taken for the number two.
        if (heard.problem != "not sure") HubWords.word(heard.text)?.let { word ->
            Log.i(TAG, "voice heard '${heard.text}' ($percent%): the Hub's \"$word\"")
            if (numberMode) keepNumberMode()
            say("heard “${heard.text}”")
            output.aiWord(word)
            return
        }
        if (heard.problem != null) {
            Log.i(TAG, "voice heard '${heard.text}' ($percent%): ${heard.problem}")
            // Shown on the glasses, so "it didn't hear me" can be told from "it heard something else". Talk that
            // has no command word in it at all isn't worth showing. A try at a command keeps the numbers up.
            if (heard.text.any { it.isLetter() }) {
                if (numberMode) keepNumberMode()
                say(if (heard.problem == "not sure") "heard “${heard.text}”, not sure ($percent%) · say it again" else "heard “${heard.text}”")
            }
            return
        }
        heard.ai?.let { word ->
            Log.i(TAG, "voice heard '${heard.text}' ($percent%): A Eye's \"$word\"")
            if (numberMode) keepNumberMode()
            say("heard “${heard.text}”")
            output.aiWord(word)
            return
        }
        Log.i(TAG, "voice heard '${heard.text}' ($percent%): ${heard.commands}")
        for (command in heard.commands) {
            // Only "rubber duck" works while the numbers aren't showing.
            if (command != Command.Wake && !numberMode) {
                Log.i(TAG, "voice: not done, the numbers aren't showing (say \"rubber duck\" first)")
                say("heard “${heard.text}” · say \"rubber duck\" first")
                break
            }
            run(command)
        }
    }

    /** A short voice status line on the glasses' top bar. */
    private fun say(text: String) = output.showVoice(numberMode, "voice: $text")

    @Volatile private var audioBytes = 0L
    private var soundProblem = ""

    // Every 5 s: is sound arriving from the glasses at all? (How loud it is says nothing: the glasses' microphone
    // goes almost silent by itself whenever nobody is speaking.)
    private val audioCheck = object : Runnable {
        override fun run() {
            if (!running) return
            val problem = if (audioBytes == 0L) "no sound from the glasses mic (is Mic on?)" else ""
            if (problem.isNotEmpty()) say(problem)
            if (problem != soundProblem) {
                soundProblem = problem
                Log.i(TAG, if (problem.isEmpty()) "voice: sound is arriving from the glasses" else "voice: $problem")
            }
            audioBytes = 0
            main.postDelayed(this, 5000)
        }
    }

    // ---- commands ----

    private fun run(command: Command) {
        val input = InputService.instance
        when (command) {
            Command.Wake -> setNumberMode(!numberMode)  // "rubber duck" again hides the numbers
            Command.Cancel -> setNumberMode(false)
            // Needs the cursor, so the glasses do it; the numbers get out of the way.
            Command.LongPress -> { setNumberMode(false); output.action(Link.ACTION_LONG_PRESS) }
            is Command.Swipe -> {
                when (command.direction) {
                    VoiceGrammar.Direction.LEFT -> input?.swipe(-1, 0)
                    VoiceGrammar.Direction.RIGHT -> input?.swipe(1, 0)
                    VoiceGrammar.Direction.UP -> input?.swipe(0, -1)
                    VoiceGrammar.Direction.DOWN -> input?.swipe(0, 1)
                }
                keepNumberMode()
            }
            is Command.Tap -> {
                val ok = input?.tapMark(command.number) == true
                output.showVoice(true, if (ok) "Tapped ${command.number}" else "No number ${command.number}")
                keepNumberMode()
            }
            Command.Back -> { input?.global(Link.GLOBAL_BACK); keepNumberMode() }
            Command.Home -> { input?.global(Link.GLOBAL_HOME); keepNumberMode() }
            Command.ScrollDown -> { input?.scroll(down = true); keepNumberMode() }
            Command.ScrollUp -> { input?.scroll(down = false); keepNumberMode() }
        }
        if (command !is Command.Tap) output.showVoice(numberMode, label(command))
    }

    private fun label(command: Command) = when (command) {
        Command.Wake -> "rubber duck"
        Command.Cancel -> "cancel"
        Command.LongPress -> "long press"
        is Command.Swipe -> "swipe " + command.direction.name.lowercase()
        is Command.Tap -> "tap ${command.number}"
        Command.Back -> "go back"
        Command.Home -> "go home"
        Command.ScrollDown -> "scroll down"
        Command.ScrollUp -> "scroll up"
    }

    private fun setNumberMode(on: Boolean) {
        numberMode = on
        numberModeNow = on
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

    companion object {
        private const val TAG = "XrLink"
        private const val NUMBER_MODE_MS = 12_000L
        private const val MODEL_ASSETS = "model-en-us"   // src/main/assets/model-en-us: Vosk's small US English model
        const val READY = "ready"

        /** For the Phone App's own screen: loading, [READY], or what went wrong. */
        @Volatile var status = "not loaded yet"
            private set

        // The speech model, loaded once and kept: loading takes a second or two.
        private var loaded: Model? = null

        /** The command words, plus the Hub's and the price list's (HubWords): the recognizer hears only these. */
        private fun grammar(): String = runCatching {
            val words = org.json.JSONArray(VoiceWords.GRAMMAR)
            val have = (0 until words.length()).map { words.getString(it) }.toHashSet()
            val all = org.json.JSONArray()
            for (i in 0 until words.length()) if (words.getString(i) != "[unk]") all.put(words.getString(i))
            for (p in HubWords.PHRASES) if (p !in have) all.put(p)
            if ("[unk]" in have) all.put("[unk]")
            all.toString()
        }.getOrElse { Log.w(TAG, "voice: couldn't add the Hub's words: $it"); VoiceWords.GRAMMAR }

        /** Loads the speech recognizer ahead of time, so it is ready when the glasses connect and a problem shows at once. */
        fun warmUp(context: Context) {
            Thread({ runCatching { recognizer(context).close() } }, "xrlink-voice-load").start()
        }

        /** A recognizer that only knows the command words. Sets [status]; logs and throws when it can't be made. */
        @Synchronized
        private fun recognizer(context: Context): Recognizer {
            try {
                val recognizer = Recognizer(model(context), Link.AUDIO_RATE.toFloat(), grammar()).apply { setWords(true) }
                if (status != READY) Log.i(TAG, "voice: speech recognizer ready")
                status = READY
                return recognizer
            } catch (e: Throwable) {
                status = "can't start: ${e.message ?: e.javaClass.simpleName}"
                Log.e(TAG, "voice can't start", e)
                throw e
            }
        }

        /**
         * Vosk reads its model from ordinary files, so the model that ships inside the app is copied out to the
         * app's own storage first (once per install of the app; about 70 MB).
         */
        private fun model(context: Context): Model {
            loaded?.let { return it }
            status = "loading the speech model…"
            val start = SystemClock.elapsedRealtime()
            val folder = File(context.filesDir, "voice-model")
            val stamp = File(folder, "copied")
            val version = MODEL_ASSETS + " " + context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
            if (runCatching { stamp.readText() }.getOrNull() != version) {
                check(!context.assets.list(MODEL_ASSETS).isNullOrEmpty()) { "the speech model is missing from the app (phone-app/src/main/assets/$MODEL_ASSETS)" }
                folder.deleteRecursively()
                copy(context.assets, MODEL_ASSETS, folder)
                stamp.writeText(version)
                Log.i(TAG, "voice: speech model copied out of the app in ${SystemClock.elapsedRealtime() - start} ms")
            }
            return Model(folder.path).also {
                loaded = it
                Log.i(TAG, "voice: speech model loaded after ${SystemClock.elapsedRealtime() - start} ms")
            }
        }

        // An asset folder lists its contents; a file lists nothing.
        private fun copy(assets: AssetManager, path: String, to: File) {
            val inside = assets.list(path).orEmpty()
            if (inside.isEmpty()) {
                to.parentFile?.mkdirs()
                assets.open(path).use { from -> to.outputStream().use { from.copyTo(it) } }
            } else {
                to.mkdirs()
                for (name in inside) copy(assets, "$path/$name", File(to, name))
            }
        }
    }
}
