package io.github.xrlink.protocol

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * A Eye's messages on the link. The glasses' camera looks where the wearer looks; the phone recognises what it
 * sees and looks things up. The numbers carry on after [Link]'s; a side that doesn't know one ignores it.
 */
object AiLink {
    // ---- glasses -> phone ----

    /** A Eye switched on or off: boolean. */
    const val MODE = 30
    /** What the camera sees around the cursor now, a few times a second: a JPEG, nothing else. */
    const val PREVIEW = 31
    /** The picture the wearer locked ("lock" / "take a picture" / "this one"): [writePictures], close-up first. */
    const val SNAPSHOT = 32
    /** A question about the locked picture: int [KIND_INFO] or [KIND_PRICES], int the question's number. */
    const val ASK = 33
    /**
     * Random information mode: say something about this: int the question's number, [writePictures], then
     * (since the shuffle) UTF what was already said about this view, one fact a line ("" for nothing yet), so
     * "again" gets a different fact. Written with [writeSaid], read with [readSaid].
     */
    const val RANDOM = 34
    /** Stop the question that is out (nothing else). Its answer, if one still comes, is thrown away. */
    const val STOP = 35

    // ---- phone -> glasses ----

    /** What the phone's own recognition makes of the preview: UTF name ("" when unsure), float how sure (0..1). */
    const val LABEL = 40
    /** A short line on how a question is getting on: UTF. */
    const val STATUS = 41
    /** An answer, or why there is none: int kind, int the question's number, boolean ok (an answer), UTF title, UTF text. */
    const val RESULT = 42
    /** The wearer said one of [AiWords]: UTF word. The glasses know what the cursor is on, so they act on it. */
    const val SAID = 43

    const val KIND_INFO = 1
    const val KIND_PRICES = 2
    const val KIND_RANDOM = 3
    /** Five to ten interesting facts about the locked thing: its history, design, colour, how it came to be. */
    const val KIND_FACTS = 4
    /** Sniffing mode: name the locked thing and look up its price at nearby stores with the local price engine. */
    const val KIND_SNIFF = 5

    /** At most this many pictures in one message, and this many bytes each. */
    const val MAX_PICTURES = 4
    const val MAX_PICTURE_BYTES = 3_000_000

    fun writePictures(d: DataOutputStream, pictures: List<ByteArray>) {
        val sent = pictures.filter { it.size <= MAX_PICTURE_BYTES }.take(MAX_PICTURES)
        d.writeInt(sent.size)
        for (p in sent) { d.writeInt(p.size); d.write(p) }
    }

    fun readPictures(d: DataInputStream): List<ByteArray> {
        val count = d.readInt()
        require(count in 0..MAX_PICTURES) { "pictures: $count" }
        return List(count) {
            val size = d.readInt()
            require(size in 0..MAX_PICTURE_BYTES) { "picture size: $size" }
            ByteArray(size).also { d.readFully(it) }
        }
    }

    /** At most this many facts ride along in a [RANDOM] message (the latest ones). */
    const val MAX_SAID = 8

    /** The facts already told about a view, one a line, the latest [MAX_SAID] of them. */
    fun writeSaid(d: DataOutputStream, said: List<String>) {
        d.writeUTF(said.takeLast(MAX_SAID).joinToString("\n") { it.replace('\n', ' ').take(400) })
    }

    /** The facts a [RANDOM] message says were already told; none from a message without that part (an older glasses app). */
    fun readSaid(d: DataInputStream): List<String> =
        if (d.available() <= 0) emptyList() else d.readUTF().split('\n').filter { it.isNotBlank() }
}

/** The view's own messages on the link (glasses -> phone). */
object ViewLink {
    /**
     * The wearer folded the phone's screen up (boolean true) or opened it again (false). Folded up, the phone
     * stops sending its picture (nothing to show it on, and the Wi-Fi and both batteries are spared); mirroring
     * itself carries on, so the picture is back the moment it is opened.
     */
    const val VIDEO_PAUSE = 50
    /**
     * How big a picture the wearer wants (the Display panel's "Phone detail"): int, the most pixels along the
     * picture's long side, one of [DETAIL_SIDES]. Bigger is sharper for small text and costs more Wi-Fi; the phone
     * still shrinks the picture when the Wi-Fi can't carry it.
     */
    const val VIDEO_DETAIL = 51

    /** Normal, high, max. */
    val DETAIL_SIDES = intArrayOf(1024, 1280, 1600)

    /**
     * Pocket mode: the phone's own screen as dark as it goes and deaf to touches, while the glasses go on seeing
     * and working it. Glasses -> phone: boolean on. Three two-finger taps in a row on the phone lift it too.
     */
    const val BLACKOUT = 52
    /** Glasses -> phone: boolean, black the screen out by itself when the phone goes into a pocket (proximity sensor covered) while the glasses are connected. */
    const val BLACKOUT_AUTO = 53
    /** Phone -> glasses: boolean on, UTF a word on it ("" when all is well, else why it can't: the input service is off). */
    const val BLACKOUT_STATE = 60
    /**
     * Phone -> glasses, in pocket mode: the dark screen is a trackpad. int what ([TRACKPAD_MOVE] with float dx, dy
     * as fractions of the phone's screen; [TRACKPAD_TAP]; [TRACKPAD_DOWN] a finger arrived; [TRACKPAD_UP]).
     */
    const val TRACKPAD = 61
    const val TRACKPAD_MOVE = 0
    const val TRACKPAD_TAP = 1
    const val TRACKPAD_DOWN = 2
    const val TRACKPAD_UP = 3
    /** The trackpad was switched on (dx 1) or off (dx 0) by a double tap on the dark screen; dy unused. */
    const val TRACKPAD_MODE = 4
    /**
     * Phone -> glasses, about once a second while the phone's screen is not changing (nothing else): the encoder
     * sends no pictures of a still screen for long (Android repeats the last one a few times, then stops), and
     * without this the glasses would take the quiet for a broken picture. No payload.
     */
    const val VIDEO_STILL = 62
}

/**
 * The words A Eye listens for. Each is also the name of a button, so a button can be pressed by looking at it and
 * saying its word. Several ways of saying a thing give the same word.
 */
object AiWords {
    const val A_EYE = "a eye"
    const val LOCK = "lock"
    const val INFO = "product info"
    const val PRICES = "prices"
    const val RANDOM = "random info"
    const val FACTS = "facts"
    /** Sniffing mode on or off: rest your eyes on an item and it looks up local prices by itself. */
    const val SNIFF = "sniff"
    const val OK = "ok"
    const val MORE = "more"
    /** On a Move button: pick that group of panels up; while one is carried: put it down. */
    const val MOVE = "move"
    /** Stop what A Eye is doing: the question that is out, random information mode. */
    const val STOP = "stop"
    /** Ask the last question again. */
    const val AGAIN = "again"
    /** On the phone's button: open or fold up the phone's screen. */
    const val PHONE = "phone"
    /** Open or close the Menu (the picture dials, text, pocket mode and the rest). */
    const val MENU = "menu"
    /** Speech tap (a Menu setting): a tap where the cursor is, like a tap on the temple. */
    const val TAP = "tap"
    /** Pocket mode on or off: the phone's own screen dark and deaf to touches. */
    const val POCKET = "pocket"
    /** The bubble fixed to the glasses ("3D lock"), back to staying put in the room ("3D unlock"), or following the head round gently ("auto lock 3D"). */
    const val LOCK_3D = "three d lock"
    const val UNLOCK_3D = "three d unlock"
    const val FOLLOW_3D = "auto lock three d"
    /** Face Lock 3D on or off: the phone screen stays in front of your face; look around inside it, turn to bring it along. */
    const val FACE_LOCK_3D = "face lock three d"
    /** Recenter everything to in front of you, wherever you are looking — the same as four taps on the temple. */
    const val CALIBRATE = "calibrate"

    /** What may be heard, and the word it means. */
    val SPOKEN: Map<String, String> = linkedMapOf(
        "a eye" to A_EYE, "eye" to A_EYE,
        "lock" to LOCK, "take a picture" to LOCK, "this one" to LOCK,
        "product info" to INFO, "product information" to INFO,
        "prices" to PRICES, "price check" to PRICES,
        "random info" to RANDOM, "random information" to RANDOM, "random facts" to RANDOM,
        "facts" to FACTS, "fun facts" to FACTS, "tell me facts" to FACTS, "more facts" to FACTS,
        "sniff" to SNIFF, "sniff mode" to SNIFF, "sniffing mode" to SNIFF, "sniffing" to SNIFF, "sniff out prices" to SNIFF,
        "okay" to OK,
        "more" to MORE,
        "move" to MOVE, "drop" to MOVE,
        "stop" to STOP, "stop that" to STOP, "never mind" to STOP,
        "again" to AGAIN, "ask again" to AGAIN, "try again" to AGAIN, "retry" to AGAIN, "refresh" to AGAIN,
        "phone" to PHONE, "screen" to PHONE, "phone screen" to PHONE,
        "menu" to MENU, "settings" to MENU, "display" to MENU, "display settings" to MENU, "picture settings" to MENU,
        "tap" to TAP, "click" to TAP,
        "pocket" to POCKET, "pocket mode" to POCKET, "black out" to POCKET,
        "three d lock" to LOCK_3D, "lock three d" to LOCK_3D, "head lock" to LOCK_3D,
        "three d unlock" to UNLOCK_3D, "unlock three d" to UNLOCK_3D, "head unlock" to UNLOCK_3D,
        // Said in any order: "auto lock 3D", "auto 3D lock", "3D auto lock". The longer ones come first in [within],
        // so "auto three d lock" is never taken for the "three d lock" inside it.
        "auto lock three d" to FOLLOW_3D, "auto three d lock" to FOLLOW_3D, "three d auto lock" to FOLLOW_3D,
        "auto three d" to FOLLOW_3D, "auto lock" to FOLLOW_3D, "follow me" to FOLLOW_3D,
        // "face lock 3D" (longer than "three d lock", so [within] finds it first and never mistakes one for the other).
        "face lock three d" to FACE_LOCK_3D, "face three d lock" to FACE_LOCK_3D, "face lock" to FACE_LOCK_3D, "facelock" to FACE_LOCK_3D,
        "calibrate" to CALIBRATE, "recenter" to CALIBRATE, "re center" to CALIBRATE, "recentre" to CALIBRATE,
    )

    /**
     * For the speech recognizer's word list. "A Eye" is listed as "eye" alone: the recognizer still hears the "a"
     * when it is said clearly, and with "a eye" in the list it took "nine" for it.
     */
    val PHRASES: List<String> = SPOKEN.keys.filter { it != "a eye" }

    /** The word an utterance is, or null unless the whole of it is one of [SPOKEN]. */
    fun word(words: List<String>): String? = SPOKEN[words.joinToString(" ")]

    /**
     * Phrases that count even with other sounds around them ("… random info …", "er, product information"):
     * the ones of two or more words, which don't come up by accident. Single words don't count that way ("stop",
     * "more", "phone" come up in any talk), nor does "this one". Longest first, so "product information" is
     * found before "product info" would be.
     */
    private val WITHIN: List<Pair<List<String>, String>> = SPOKEN.entries
        .map { it.key.split(' ') to it.value }
        .filter { it.first.size >= 2 && it.first != listOf("this", "one") }
        .sortedByDescending { it.first.size }

    /** A phrase found inside an utterance: the word it means and where its words are, or null. */
    fun within(words: List<String>): Pair<String, IntRange>? {
        for ((phrase, word) in WITHIN) {
            for (start in 0..words.size - phrase.size)
                if (words.subList(start, start + phrase.size) == phrase) return word to (start until start + phrase.size)
        }
        return null
    }
}
