package io.github.xrlink.protocol

import io.github.xrlink.protocol.VoiceGrammar.Command
import io.github.xrlink.protocol.VoiceGrammar.Direction
import kotlin.test.Test
import kotlin.test.assertEquals

class VoiceStreamTest {
    private val stream = VoiceStream()
    private var numbers = false

    // Feeds one transcript and carries out what came back, as the phone does.
    private fun feed(text: String, settled: Boolean = false): List<Command> {
        val commands = stream.update(text, numbers, settled).commands
        for (c in commands) when (c) {
            Command.Wake -> numbers = !numbers
            Command.Cancel -> numbers = false
            is Command.Tap -> numbers = true
            else -> {}
        }
        return commands
    }

    @Test
    fun commandsInOneTranscriptThatNeverEnds() {
        assertEquals(emptyList(), feed("rubber"))
        assertEquals(listOf(Command.Wake), feed("rubber duck"))
        assertEquals(emptyList(), feed("rubber duck"))
        assertEquals(emptyList(), feed("rubber duck", settled = true))
        assertEquals(emptyList(), feed("rubber duck seven"))
        assertEquals(listOf(Command.Tap(7)), feed("rubber duck seven", settled = true))
        assertEquals(listOf(Command.Swipe(Direction.LEFT)), feed("rubber duck seven swipe left", settled = true))
        assertEquals(emptyList(), feed("rubber duck seven swipe left twenty"))
        assertEquals(listOf(Command.Tap(21)), feed("rubber duck seven swipe left twenty one", settled = true))
        assertEquals(listOf(Command.Cancel), feed("rubber duck seven swipe left twenty one cancel", settled = true))
        assertEquals(emptyList(), feed("rubber duck seven swipe left twenty one cancel what's for dinner", settled = true))
        assertEquals(listOf(Command.Wake), feed("rubber duck seven swipe left twenty one cancel what's for dinner robber dock"))
        // Said again while the numbers show: waits in case a command follows, then hides them.
        val again = "rubber duck seven swipe left twenty one cancel what's for dinner robber dock rubber duck"
        assertEquals(emptyList(), feed(again))
        assertEquals(listOf(Command.Wake), feed(again, settled = true))
        assertEquals(false, numbers)
    }

    @Test
    fun wakeAndCommandTogether() {
        numbers = true
        assertEquals(listOf(Command.Tap(5)), feed("rubber duck five", settled = true))
        stream.reset(); numbers = false
        assertEquals(listOf(Command.Wake, Command.Swipe(Direction.UP)), feed("rubber duck swipe up", settled = true))
    }

    @Test
    fun halfAWakePhraseWaits() {
        assertEquals(emptyList(), feed("hello rubber", settled = true))
        assertEquals("rubber", stream.pending)
        assertEquals(listOf(Command.Wake), feed("hello rubber duck"))
    }

    @Test
    fun rewrittenTranscriptDoesNotRepeat() {
        assertEquals(listOf(Command.Wake), feed("rubber duck"))
        assertEquals(emptyList(), feed("rubberduck"))
        assertEquals(listOf(Command.Tap(3)), feed("rubberduck 3", settled = true))
    }

    @Test
    fun ordinaryTalkDoesNothing() {
        assertEquals(emptyList(), feed("go home and swipe left", settled = true))
    }
}
