package io.github.xrlink.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LinkTest {
    @Test
    fun messagesRoundTrip() {
        val bytes = ByteArrayOutputStream()
        val w = LinkWriter(bytes)
        w.send(Link.HELLO) { it.writeInt(Link.VERSION); it.writeUTF("123456") }
        w.point(Link.TAP, 0.25f, 0.75f)
        w.text("héllo 👋")
        w.sendVideo(Link.FLAG_KEY, 42L, byteArrayOf(9, 8, 7, 6), 1, 2)
        w.key(Link.KEY_ENTER)

        val r = LinkReader(ByteArrayInputStream(bytes.toByteArray()))
        r.read().let { m ->
            assertEquals(Link.HELLO, m.type)
            val d = m.body(); assertEquals(Link.VERSION, d.readInt()); assertEquals("123456", d.readUTF())
        }
        r.read().let { m -> val d = m.body(); assertEquals(Link.TAP, m.type); assertEquals(0.25f, d.readFloat()); assertEquals(0.75f, d.readFloat()) }
        r.read().let { m -> assertEquals("héllo 👋", m.body().readUTF()) }
        r.read().let { m ->
            val f = m.videoFrame()
            assertTrue(f.isKey); assertEquals(42L, f.ptsUs); assertEquals(listOf<Byte>(8, 7), f.data.toList())
        }
        r.read().let { m -> assertEquals(Link.KEY_ENTER, m.body().readInt()) }
        assertFailsWith<EOFException> { r.read() }
    }
}
