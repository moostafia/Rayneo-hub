package io.github.xrlink.protocol

import io.github.xrlink.protocol.VoiceGrammar.Command
import io.github.xrlink.protocol.VoiceGrammar.Direction

/**
 * The words voice tapping listens for, and how they turn into commands.
 *
 * The phone's speech recognizer (Vosk, which runs on the phone itself) is told these words and nothing else,
 * so it never has to guess between "two", "to" and "too": it can only answer with a word from this list, or
 * "[unk]" for any other sound.
 */
object VoiceWords {
    /** What the recognizer answers for speech that isn't one of the words below. */
    const val UNKNOWN = "[unk]"

    private val UNITS = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
    private val TEENS = listOf("ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val TENS = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val DIRECTIONS = mapOf("left" to Direction.LEFT, "right" to Direction.RIGHT, "up" to Direction.UP, "down" to Direction.DOWN)

    /** Everything the recognizer may hear: voice tapping's words, then A Eye's ([AiWords]). */
    val PHRASES: List<String> = listOf("rubber duck") + UNITS + TEENS + TENS + listOf("number", "tap",
        "swipe left", "swipe right", "swipe up", "swipe down", "next page", "previous page", "long press",
        "go back", "go home", "back", "home", "scroll down", "scroll up", "cancel")
        .plus(AiWords.PHRASES).distinct() + UNKNOWN  // "tap" is in both lists: once is enough for the recognizer

    /** [PHRASES] as the JSON list Vosk's recognizer takes. */
    val GRAMMAR: String = PHRASES.joinToString(", ", "[", "]") { "\"$it\"" }

    /** At most this many commands in one breath ("seven, swipe left"); more is somebody talking, not commands. */
    private const val MAX_COMMANDS = 3

    /**
     * The commands an utterance spells out, or null unless every word of it belongs to a command.
     * "rubber duck" / "seven" / "number twenty three" / "tap seven" / "swipe left" / "next page" / "long press" /
     * "go back" / "go home" / "scroll down" / "cancel", one after another.
     */
    fun commands(words: List<String>): List<Command>? {
        val out = ArrayList<Command>()
        var i = 0
        while (i < words.size) {
            val w = words[i]
            val next = words.getOrNull(i + 1)
            val two: Command? = when {
                w == "rubber" && next == "duck" -> Command.Wake
                w == "swipe" && next in DIRECTIONS -> Command.Swipe(DIRECTIONS.getValue(next!!))
                w == "next" && next == "page" -> Command.Swipe(Direction.LEFT)
                w == "previous" && next == "page" -> Command.Swipe(Direction.RIGHT)
                w == "long" && next == "press" -> Command.LongPress
                w == "go" && next == "back" -> Command.Back
                w == "go" && next == "home" -> Command.Home
                w == "scroll" && next == "down" -> Command.ScrollDown
                w == "scroll" && next == "up" -> Command.ScrollUp
                else -> null
            }
            if (two != null) { out += two; i += 2; continue }
            val one: Command? = when (w) {
                "cancel" -> Command.Cancel
                "back" -> Command.Back
                "home" -> Command.Home
                else -> null
            }
            if (one != null) { out += one; i += 1; continue }
            // A number, with or without "tap" / "number" / "tap number" in front.
            var j = i
            if (words.getOrNull(j) == "tap") j++
            if (words.getOrNull(j) == "number") j++
            val n = words.getOrNull(j) ?: return null
            val number = when {
                n in UNITS -> { j += 1; UNITS.indexOf(n) + 1 }
                n in TEENS -> { j += 1; TEENS.indexOf(n) + 10 }
                n in TENS -> {
                    val unit = words.getOrNull(j + 1)
                    if (unit != null && unit in UNITS) { j += 2; (TENS.indexOf(n) + 2) * 10 + UNITS.indexOf(unit) + 1 }
                    else { j += 1; (TENS.indexOf(n) + 2) * 10 }
                }
                else -> return null
            }
            out += Command.Tap(number)
            i = j
        }
        return if (out.isEmpty() || out.size > MAX_COMMANDS) null else out
    }
}

/** What [VoiceEngine] needs from a speech recognizer: Vosk's on the phone, a scripted one in the tests. */
interface SpeechDecoder {
    /** Takes [length] bytes of 16-bit mono sound. True when the speaker just stopped: [result] then has what was said. */
    fun accept(pcm: ByteArray, length: Int): Boolean
    /** What is being said right now, as Vosk writes it: {"partial" : "rubber duck"} */
    fun partial(): String
    /** What was just said, word by word with how sure the recognizer is: {"result" : [{"conf" : 0.97, "word" : "seven"}], "text" : "seven"} */
    fun result(): String
}

/**
 * Turns the glasses' microphone sound into voice commands, with a recognizer that only knows [VoiceWords].
 *
 * A command counts when it is said on its own: the speaker stops, and everything said since the last stop was
 * commands and nothing else. "Seven" taps 7; "we need seven of those" does nothing, because the other words
 * come back as "[unk]". That, and the recognizer's own confidence, keeps talk nearby from tapping things.
 *
 * One shortcut: outside number mode "rubber duck" acts while the speaker is still finishing the word, so the
 * numbers come up at once instead of half a second later.
 */
class VoiceEngine(private val decoder: SpeechDecoder, private val sampleRate: Int = Link.AUDIO_RATE) {
    /**
     * Something said. [commands] is what to do about it (empty: nothing); [text] is what was heard; [confidence]
     * is the recognizer's lowest per-word confidence (0..1); [problem] says why nothing is done, when nothing is.
     */
    class Heard(val commands: List<Command>, val text: String, val confidence: Float, val problem: String?,
                /** One of [AiWords] when that is what was said (then [commands] is empty). */
                val ai: String? = null)

    private var audioMs = 0L       // sound taken so far, in milliseconds of sound (not clock time)
    private var partial = ""
    private var partialSince = 0L
    private var wakeTaken = false  // "rubber duck" already acted in the utterance in progress

    /**
     * Takes the next piece of sound. Returns what was said when the speaker just finished an utterance (or just
     * said "rubber duck" outside number mode), null otherwise.
     */
    fun feed(pcm: ByteArray, length: Int, numberMode: Boolean): Heard? {
        audioMs += length / 2 * 1000L / sampleRate
        if (decoder.accept(pcm, length)) return finished(decoder.result())
        val now = VoskJson.partial(decoder.partial())
        if (now != partial) { partial = now; partialSince = audioMs }
        // "Rubber duck" and nothing else so far, for a moment (not a guess that flickers past): numbers up now.
        if (!numberMode && !wakeTaken && now == "rubber duck" && audioMs - partialSince >= WAKE_HOLD_MS) {
            wakeTaken = true
            return Heard(listOf(Command.Wake), now, 1f, null)
        }
        return null
    }

    private fun finished(json: String): Heard? {
        val took = wakeTaken
        wakeTaken = false
        partial = ""
        val words = VoskJson.words(json)
        if (words.isEmpty()) return null
        val text = words.joinToString(" ") { it.first }.replace(VoiceWords.UNKNOWN, "…")
        val confidence = words.minOf { it.second }
        // A Eye's words first: "this one" is one of them, and is not "one" with something in front.
        AiWords.word(words.map { it.first })?.let { word ->
            return if (confidence < MIN_CONFIDENCE) Heard(emptyList(), text, confidence, "not sure")
            else Heard(emptyList(), text, confidence, null, word)
        }
        val commands = VoiceWords.commands(words.map { it.first })
        if (commands == null) {
            // Not a command and not an A Eye word on its own. An A Eye phrase of several words said with
            // something around it ("er, random info", "… product info …") still counts: those don't come up
            // by accident. Only the phrase's own words have to be heard surely; the rest is noise anyway.
            AiWords.within(words.map { it.first })?.let { (word, at) ->
                val sure = words.slice(at).minOf { it.second }
                return if (sure < MIN_CONFIDENCE) Heard(emptyList(), text, sure, "not sure")
                else Heard(emptyList(), text, sure, null, word)
            }
            return Heard(emptyList(), text, confidence, "not a command")
        }
        if (confidence < MIN_CONFIDENCE) return Heard(emptyList(), text, confidence, "not sure")
        // The "rubber duck" that already acted (above) isn't done twice.
        val left = if (took && commands.first() == Command.Wake) commands.drop(1) else commands
        return if (left.isEmpty()) null else Heard(left, text, confidence, null)
    }

    companion object {
        /** Below this (the recognizer's own 0..1 confidence for its least sure word), a command is not carried out. */
        const val MIN_CONFIDENCE = 0.5f
        /** "Rubber duck" has to stand this long (of sound) before it acts early. */
        const val WAKE_HOLD_MS = 120L
    }
}

/** Reads the two small JSON texts Vosk's recognizer writes. Its words are plain lowercase words, never quoted or escaped. */
object VoskJson {
    private val PARTIAL = Regex("\"partial\"\\s*:\\s*\"([^\"]*)\"")
    private val ENTRY = Regex("\\{[^{}]*\\}")
    private val WORD = Regex("\"word\"\\s*:\\s*\"([^\"]*)\"")
    private val CONF = Regex("\"conf\"\\s*:\\s*([-+0-9.eE]+)")
    private val TEXT = Regex("\"text\"\\s*:\\s*\"([^\"]*)\"")

    /** The utterance in progress: {"partial" : "rubber duck"} gives "rubber duck". */
    fun partial(json: String): String = PARTIAL.find(json)?.groupValues?.get(1)?.trim().orEmpty()

    /**
     * A finished utterance's words, each with the recognizer's confidence (0..1). Without the word list
     * (the recognizer wasn't asked for it), the words of "text", all with confidence 1.
     */
    fun words(json: String): List<Pair<String, Float>> {
        val at = json.indexOf("\"result\"")
        if (at >= 0) {
            val list = ENTRY.findAll(json, at).mapNotNull { m ->
                val word = WORD.find(m.value)?.groupValues?.get(1)?.trim().orEmpty()
                if (word.isEmpty()) null else word to (CONF.find(m.value)?.groupValues?.get(1)?.toFloatOrNull() ?: 1f)
            }.toList()
            if (list.isNotEmpty()) return list
        }
        val text = TEXT.find(json)?.groupValues?.get(1)?.trim().orEmpty()
        return if (text.isEmpty()) emptyList() else text.split(Regex("\\s+")).map { it to 1f }
    }
}
