package io.github.xrlink.protocol

import io.github.xrlink.protocol.VoiceGrammar.Command

/**
 * Picks the commands out of a speech recognizer's running transcript as they are said.
 *
 * Fed a stream of sound (the glasses' microphone) instead of the phone's own mic, a recognizer may never decide a
 * sentence is over: it just keeps adding words to one transcript. So commands can't wait for a final result. Each
 * new transcript goes to [update]; the words already acted on (or passed over) are skipped, so "rubber duck", then
 * "seven", then "swipe left" all count even when they pile up in one transcript.
 *
 * "Rubber duck" acts the moment it's heard when the numbers are hidden. Everything else waits until the transcript
 * has settled (unchanged for a moment, or final), so "twenty" can still become "twenty one" and "rubber duck seven"
 * stays one command when the numbers already show.
 */
class VoiceStream {
    /** What one transcript led to: commands to carry out now, and words heard that weren't a command. */
    class Step(val commands: List<Command>, val passedOver: String)

    /** Words of the current transcript already acted on or passed over. */
    private var used = 0
    private var words: List<String> = emptyList()

    /** Starts over for a new transcript (a new listening stretch). */
    fun reset() {
        used = 0
        words = emptyList()
    }

    /** Words of the current transcript not acted on yet. */
    val pending: String get() = words.drop(used).joinToString(" ")

    /** How long the current transcript is, in words. */
    val length: Int get() = words.size

    /**
     * The recognizer's newest transcript [text]. [settled]: it hasn't changed for a moment, or the recognizer says
     * it's final. [numberMode]: whether the numbers show right now.
     */
    fun update(text: String, numberMode: Boolean, settled: Boolean): Step {
        words = VoiceGrammar.words(text)
        // The recognizer rewrote what it heard into fewer words: what's left was all seen already.
        if (words.size < used) used = words.size
        val commands = ArrayList<Command>()
        var passed = ""
        var mode = numberMode
        while (used < words.size) {
            val tail = words.subList(used, words.size)
            // "Rubber duck" with the numbers hidden: on at once, whatever came before it is dropped.
            val wake = VoiceGrammar.wakeEnd(tail)
            if (wake >= 0 && !mode) {
                commands += Command.Wake
                mode = true
                used += wake
                continue
            }
            if (!settled) break
            // A last "rubber" may be the wake phrase's first half: it stays for the next transcript.
            val keep = if (VoiceGrammar.mayStartWake(tail.last())) 1 else 0
            val use = tail.subList(0, tail.size - keep)
            if (use.isEmpty()) break
            val text = use.joinToString(" ")
            val command = VoiceGrammar.parse(text, mode)
            if (command != null) {
                commands += command
                if (command == Command.Wake) mode = !mode
            } else {
                passed = text
            }
            used += use.size
            break
        }
        return Step(commands, passed)
    }
}
