package io.github.xrlink.protocol

import io.github.xrlink.protocol.VoiceGrammar.Command
import io.github.xrlink.protocol.VoiceGrammar.Direction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoiceEngineTest {
    /** A recognizer that says what the script tells it to: one entry per 40 ms piece of sound. */
    private class Script(private val steps: List<String>) : SpeechDecoder {
        private var at = -1
        override fun accept(pcm: ByteArray, length: Int): Boolean { at++; return steps[at].startsWith("=") }
        override fun partial() = "{\n  \"partial\" : \"${steps[at]}\"\n}"
        override fun result(): String {
            // "=seven:0.9 eight" is a finished utterance; a word without a number has confidence 1.
            val words = steps[at].drop(1).trim().split(" ").filter { it.isNotEmpty() }.map { it.substringBefore(':') to (it.substringAfter(':', "1").toFloat()) }
            if (words.isEmpty()) return "{\n  \"text\" : \"\"\n}"
            return "{\n  \"result\" : [" + words.joinToString(", ") { "{\n      \"conf\" : ${it.second},\n      \"end\" : 1.0,\n      \"start\" : 0.5,\n      \"word\" : \"${it.first}\"\n    }" } +
                "],\n  \"text\" : \"${words.joinToString(" ") { it.first }}\"\n}"
        }
    }

    private val piece = ByteArray(1280)  // 40 ms at 16 kHz

    /** Runs a script; [modeAfterWake] switches number mode on once "rubber duck" has acted, as the phone does. */
    private fun run(vararg steps: String, numberMode: Boolean = false): List<VoiceEngine.Heard> {
        val engine = VoiceEngine(Script(steps.toList()), 16000)
        var mode = numberMode
        val out = ArrayList<VoiceEngine.Heard>()
        for (s in steps) engine.feed(piece, piece.size, mode)?.let { h ->
            out += h
            for (c in h.commands) if (c == Command.Wake) mode = !mode
        }
        return out
    }

    @Test fun wordsBecomeCommands() {
        assertEquals(listOf<Command>(Command.Wake), VoiceWords.commands(listOf("rubber", "duck")))
        assertEquals(listOf<Command>(Command.Tap(7)), VoiceWords.commands(listOf("seven")))
        assertEquals(listOf<Command>(Command.Tap(23)), VoiceWords.commands(listOf("number", "twenty", "three")))
        assertEquals(listOf<Command>(Command.Tap(40)), VoiceWords.commands(listOf("tap", "forty")))
        assertEquals(listOf<Command>(Command.Tap(16)), VoiceWords.commands(listOf("tap", "number", "sixteen")))
        assertEquals(listOf(Command.Tap(7), Command.Swipe(Direction.LEFT)), VoiceWords.commands(listOf("seven", "swipe", "left")))
        assertEquals(listOf<Command>(Command.Swipe(Direction.RIGHT)), VoiceWords.commands(listOf("previous", "page")))
        assertEquals(listOf(Command.Back, Command.Home), VoiceWords.commands(listOf("go", "back", "home")))
        assertEquals(listOf(Command.Tap(20), Command.Tap(12)), VoiceWords.commands(listOf("twenty", "twelve")))
    }

    @Test fun anythingElseIsNotACommand() {
        assertNull(VoiceWords.commands(listOf("seven", "[unk]")))
        assertNull(VoiceWords.commands(listOf("rubber")))
        assertNull(VoiceWords.commands(listOf("swipe")))
        assertNull(VoiceWords.commands(listOf("left", "right", "ten")))
        assertNull(VoiceWords.commands(listOf("go")))
        assertNull(VoiceWords.commands(listOf("number")))
        assertNull(VoiceWords.commands(emptyList()))
        assertNull(VoiceWords.commands(listOf("one", "two", "three", "four")))  // counting out loud
    }

    @Test fun everyGrammarWordIsUsable() {
        // Each phrase the recognizer is given is a command by itself, or part of one ("number", "tap").
        // or one of A Eye's words.
        for (p in VoiceWords.PHRASES - setOf(VoiceWords.UNKNOWN, "number", "tap"))
            assertTrue(VoiceWords.commands(p.split(" ")) != null || AiWords.word(p.split(" ")) != null, p)
        assertEquals(VoiceWords.PHRASES.size, VoiceWords.PHRASES.toSet().size)
        assertTrue(VoiceWords.GRAMMAR.startsWith("[\"rubber duck\", \"one\"") && VoiceWords.GRAMMAR.endsWith("\"[unk]\"]"))
    }

    @Test fun rubberDuckActsEarlyAndOnlyOnce() {
        val heard = run("", "rubber", "rubber duck", "rubber duck", "rubber duck", "rubber duck", "rubber duck", "=rubber duck", "", "")
        assertEquals(1, heard.size)
        assertEquals(listOf<Command>(Command.Wake), heard[0].commands)
    }

    @Test fun numbersActWhenTheSpeakerStops() {
        val heard = run("", "seven", "seven", "seven", "=seven", "", "swipe", "swipe left", "=swipe left", numberMode = true)
        assertEquals(listOf(listOf<Command>(Command.Tap(7)), listOf<Command>(Command.Swipe(Direction.LEFT))), heard.map { it.commands })
    }

    @Test fun rubberDuckWaitsForTheStopInNumberMode() {
        // Hiding the numbers isn't done on a half-heard guess.
        val heard = run("rubber duck", "rubber duck", "rubber duck", "rubber duck", "rubber duck", "=rubber duck", numberMode = true)
        assertEquals(1, heard.size)
        assertEquals(listOf<Command>(Command.Wake), heard[0].commands)
    }

    @Test fun rubberDuckThenANumberInOneBreath() {
        val heard = run("rubber", "rubber duck", "rubber duck", "rubber duck", "rubber duck", "rubber duck seven", "=rubber duck seven")
        assertEquals(listOf(listOf<Command>(Command.Wake), listOf<Command>(Command.Tap(7))), heard.map { it.commands })
    }

    @Test fun talkIsIgnored() {
        val heard = run("[unk]", "[unk] eight", "=[unk] eight [unk]", "", "two", "=two:0.3", numberMode = true)
        assertEquals(2, heard.size)
        assertTrue(heard.all { it.commands.isEmpty() })
        assertEquals("… eight …", heard[0].text)
        assertEquals("not a command", heard[0].problem)
        assertEquals("not sure", heard[1].problem)
    }

    @Test fun aGuessThatFlickersPastDoesNotWake() {
        // "rubber duck" for one 40 ms piece only, then it turns out to be something else.
        val heard = run("rubber", "rubber duck", "rubber back", "rubber [unk]", "=rubber [unk]")
        assertEquals(1, heard.size)
        assertTrue(heard[0].commands.isEmpty())
    }

    @Test fun aEyeWordsAreHeardWhole() {
        // Every way of saying a thing gives its word; the numbers needn't be showing.
        for ((spoken, word) in AiWords.SPOKEN) {
            val heard = run("", "=$spoken").single()
            assertEquals(word, heard.ai, spoken)
            assertTrue(heard.commands.isEmpty())
            assertNull(heard.problem)
        }
        // "this one" locks; it does not tap number one, with the numbers showing or not.
        assertEquals(AiWords.LOCK, run("=this one", numberMode = true).single().ai)
        // Inside other talk a single word is nothing, and an unsure one is not acted on.
        assertNull(run("=lock [unk]").single().ai)
        assertNull(run("=[unk] stop [unk]").single().ai)
        assertEquals("not a command", run("=the prices").single().problem)
        // A phrase of several words counts even with noise around it (as "random info" came back from the
        // glasses: "[unk] random info one [unk]"), as long as the phrase itself was heard surely.
        assertEquals(AiWords.RANDOM, run("=[unk] random info one [unk]").single().ai)
        assertEquals(AiWords.RANDOM, run("=random info [unk]").single().ai)
        assertEquals(AiWords.INFO, run("=[unk]:0.2 product information").single().ai)
        assertEquals(AiWords.LOCK, run("=[unk] take a picture").single().ai)
        assertEquals("not sure", run("=[unk] random:0.3 info").single().problem)
        // "this one" is everyday talk: whole or not at all.
        assertNull(run("=[unk] this one").single().ai)
        val unsure = run("=okay:0.3").single()
        assertNull(unsure.ai)
        assertEquals("not sure", unsure.problem)
        // Voice tapping's own words still are what they were.
        assertEquals(listOf<Command>(Command.Tap(1)), run("=one", numberMode = true).single().commands)
        assertNull(run("=seven", numberMode = true).single().ai)
    }

    @Test fun aEyePicturesGoThroughWhole() {
        val pictures = listOf(byteArrayOf(1, 2, 3), ByteArray(0), ByteArray(70_000) { it.toByte() })
        val bytes = java.io.ByteArrayOutputStream()
        AiLink.writePictures(java.io.DataOutputStream(bytes), pictures)
        val back = AiLink.readPictures(java.io.DataInputStream(bytes.toByteArray().inputStream()))
        assertEquals(pictures.map { it.toList() }, back.map { it.toList() })
        // What was already said rides behind the pictures; a message without it (an older glasses app) means nothing said.
        val said = (1..10).map { "fact $it\nwith a line break" }
        val out2 = java.io.ByteArrayOutputStream()
        AiLink.writePictures(java.io.DataOutputStream(out2), pictures); AiLink.writeSaid(java.io.DataOutputStream(out2), said)
        val in2 = java.io.DataInputStream(out2.toByteArray().inputStream())
        AiLink.readPictures(in2)
        assertEquals((3..10).map { "fact $it with a line break" }, AiLink.readSaid(in2))
        assertEquals(emptyList<String>(), AiLink.readSaid(java.io.DataInputStream(bytes.toByteArray().inputStream()).also { AiLink.readPictures(it) }))
        val out3 = java.io.ByteArrayOutputStream()
        AiLink.writeSaid(java.io.DataOutputStream(out3), emptyList())
        assertEquals(emptyList<String>(), AiLink.readSaid(java.io.DataInputStream(out3.toByteArray().inputStream())))
    }

    @Test fun silenceSaysNothing() {
        assertTrue(run("", "", "=", "", "").isEmpty())
    }

    @Test fun readsVoskJson() {
        assertEquals("rubber duck", VoskJson.partial("{\n  \"partial\" : \"rubber duck\"\n}"))
        assertEquals("", VoskJson.partial("{\n  \"partial\" : \"\"\n}"))
        val json = "{\n  \"result\" : [{\n      \"conf\" : 0.812345,\n      \"end\" : 1.11,\n      \"start\" : 0.87,\n      \"word\" : \"ninety\"\n    }, {\n      \"conf\" : 1.000000,\n      \"end\" : 1.5,\n      \"start\" : 1.11,\n      \"word\" : \"nine\"\n    }],\n  \"text\" : \"ninety nine\"\n}"
        assertEquals(listOf("ninety" to 0.812345f, "nine" to 1f), VoskJson.words(json))
        assertEquals(listOf("go" to 1f, "back" to 1f), VoskJson.words("{\"text\" : \"go back\"}"))
        assertTrue(VoskJson.words("{\n  \"text\" : \"\"\n}").isEmpty())
    }
}
