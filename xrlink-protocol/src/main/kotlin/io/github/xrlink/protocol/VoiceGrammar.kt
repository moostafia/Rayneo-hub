package io.github.xrlink.protocol

/**
 * The spoken commands. "Rubber duck" is the wake phrase: it numbers everything you can tap (number mode), and said
 * again it hides the numbers. While the numbers show, say a number ("seven", "number seven") to tap it, "swipe
 * left" / "right" / "up" / "down" (or "next page" / "previous page") to swipe the screen, "long press" to press
 * where you look for a second, "go back", "go home", "scroll down" / "up", or "cancel". "Rubber duck seven" or
 * "rubber duck swipe left" work in one go. Outside number mode nothing else counts, so ordinary talking does
 * nothing.
 */
object VoiceGrammar {
    sealed interface Command {
        /** "Rubber duck" on its own: numbers on, or off when they already show. */
        data object Wake : Command
        data object Cancel : Command
        data class Tap(val number: Int) : Command
        /** Swipe the whole screen the way the finger moves (LEFT goes to the next home screen page). */
        data class Swipe(val direction: Direction) : Command
        /** Press where the cursor is for a second. */
        data object LongPress : Command
        data object Back : Command
        data object Home : Command
        data object ScrollDown : Command
        data object ScrollUp : Command
    }

    enum class Direction { LEFT, RIGHT, UP, DOWN }

    /** Words the recognizer should expect (passed to it as hints). */
    val HINTS: List<String> = listOf("rubber duck", "number", "swipe left", "swipe right", "swipe up", "swipe down",
        "next page", "previous page", "long press", "cancel", "go back", "go home", "scroll down", "scroll up") +
        (1..30).map { it.toString() }

    /** What [heard] means, given whether number mode is on; null when it is not a command. */
    fun parse(heard: String, numberMode: Boolean): Command? {
        val words = normalize(heard)
        if (words.isEmpty()) return null
        val wakeEnd = wakeEnd(words)
        val woke = wakeEnd >= 0
        if (!woke && !numberMode) return null
        val rest = if (woke) words.drop(wakeEnd) else words
        val restText = rest.joinToString(" ")

        if (rest.any { it in CANCEL_WORDS } || "never mind" in restText) return Command.Cancel
        if ("long press" in restText || "press and hold" in restText || rest.firstOrNull() == "press") return Command.LongPress
        // "Swipe left", "slide left", "next page" ...
        if (rest.any { it in SWIPE_WORDS } || "page" in rest) {
            when {
                "left" in rest || "next" in rest -> return Command.Swipe(Direction.LEFT)
                "right" in rest || "previous" in rest || "last" in rest -> return Command.Swipe(Direction.RIGHT)
                "up" in rest -> return Command.Swipe(Direction.UP)
                "down" in rest -> return Command.Swipe(Direction.DOWN)
            }
        }
        numberIn(rest)?.let { return Command.Tap(it) }
        when {
            "back" in rest -> return Command.Back
            "home" in rest -> return Command.Home
            "down" in rest -> return Command.ScrollDown
            "up" in rest -> return Command.ScrollUp
        }
        return if (woke) Command.Wake else null
    }

    /** Where the wake phrase ends in [words] ("rubber duck", "rubberduck", or how recognizers mishear it), or -1. */
    fun wakeEnd(words: List<String>): Int {
        for (i in words.indices) {
            if (words[i] in WAKE_JOINED) return i + 1
            if (words[i] in RUBBER && words.getOrNull(i + 1) in DUCK) return i + 2
        }
        return -1
    }

    /** The first number in [words] ("7", "seven", "twenty one", "number 12"), or null. */
    fun numberIn(words: List<String>): Int? {
        var i = 0
        while (i < words.size) {
            val w = words[i]
            w.toIntOrNull()?.let { if (it in 1..999) return it }
            val tens = TENS[w]
            if (tens != null) {
                val unit = words.getOrNull(i + 1)?.let { UNITS[it] }
                return if (unit != null && unit in 1..9) tens + unit else tens
            }
            UNITS[w]?.let { if (it > 0) return it }
            TEENS[w]?.let { return it }
            i++
        }
        return null
    }

    /** Whether [word] may be the first half of the wake phrase ("rubber"), its second half still to come. */
    fun mayStartWake(word: String) = word in RUBBER

    /** The words of [text] as the grammar reads them. */
    fun words(text: String): List<String> = normalize(text)

    // Lower case, punctuation off, "twenty-one" split, "#7" / "no. 7" cleaned, and words recognizers mishear
    // for numbers ("to", "for", "ate") mapped back.
    private fun normalize(text: String): List<String> =
        text.lowercase().replace('-', ' ').replace(Regex("[^a-z0-9 ]"), " ").split(' ')
            .filter { it.isNotBlank() }
            .map { SOUNDS_LIKE[it] ?: it }

    private val RUBBER = setOf("rubber", "robber", "rubbers", "ruber", "rubba", "rubbery", "lubber", "rubbed", "rover",
        "rabbit", "ruble", "rubble")
    private val DUCK = setOf("duck", "ducky", "duckie", "ducks", "duc", "duk", "dock", "doc", "tuck", "duct", "dug", "dutch",
        "doug", "dark", "deck", "luck", "buck", "stuck")
    private val WAKE_JOINED = setOf("rubberduck", "rubberducky", "rubberducks", "robberduck")
    private val SWIPE_WORDS = setOf("swipe", "swipes", "swiped", "swype", "slide", "flick", "wipe", "sweep")
    private val CANCEL_WORDS = setOf("cancel", "stop", "exit", "done", "close", "nevermind")
    private val SOUNDS_LIKE = mapOf(
        "won" to "one", "to" to "two", "too" to "two", "tu" to "two", "tree" to "three", "for" to "four",
        "fore" to "four", "ate" to "eight", "nein" to "nine", "sex" to "six",
    )
    private val UNITS = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9,
    )
    private val TEENS = mapOf(
        "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15,
        "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
    )
    private val TENS = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60)
}
