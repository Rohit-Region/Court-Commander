package com.courtcommander.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class LiveVideoTest {
    private val config = 2 // MediaCodec.BUFFER_FLAG_CODEC_CONFIG
    private val key = 1 // MediaCodec.BUFFER_FLAG_KEY_FRAME

    @Test
    fun packetsComeBackAsSent() {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        LivePacket.writeHello(out, 1280, 720)
        LivePacket(config, byteArrayOf(0, 0, 0, 1, 103)).write(out)
        LivePacket(key, ByteArray(5000) { it.toByte() }).write(out)
        val input = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        assertEquals(1280 to 720, LivePacket.readHello(input))
        assertTrue(LivePacket.read(input).isConfig)
        val k = LivePacket.read(input)
        assertTrue(k.isKey)
        assertArrayEquals(ByteArray(5000) { it.toByte() }, k.data)
    }

    @Test
    fun anythingElseOnThePortIsRefused() {
        val input = DataInputStream(ByteArrayInputStream("HTTP/1.1 200 OK\r\n".toByteArray()))
        assertNull(LivePacket.readHello(input))
    }

    @Test
    fun aSlowLinkSkipsToTheNextWholePictureInsteadOfFallingBehind() {
        val q = LiveQueue(maxBehind = 3)
        assertFalse(q.offer(LivePacket(key, byteArrayOf(1))))
        repeat(3) { assertFalse(q.offer(LivePacket(0, byteArrayOf(2)))) }
        // A fifth waiting picture: the backlog is dropped and a key frame is asked for.
        assertTrue(q.offer(LivePacket(0, byteArrayOf(3))))
        assertNull(q.take(0))
        // Pictures that need the dropped ones are skipped until the key frame comes.
        assertFalse(q.offer(LivePacket(0, byteArrayOf(4))))
        assertNull(q.take(0))
        q.offer(LivePacket(key, byteArrayOf(5)))
        assertEquals(5.toByte(), q.take(0)!!.data[0])
    }

    @Test
    fun thePictureKeepsTheScreensShape() {
        assertEquals(1280 to 720, LiveVideo.size(1920, 1080))
        assertEquals(720 to 1280, LiveVideo.size(1080, 1920))
    }
}
