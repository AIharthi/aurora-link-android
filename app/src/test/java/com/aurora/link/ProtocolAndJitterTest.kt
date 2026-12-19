package com.aurora.link

import com.aurora.link.audio.JitterBuffer
import com.aurora.link.net.Protocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolAndJitterTest {
    @Test
    fun packetHeaderRoundTrip() {
        val pcm = ByteArray(960) { (it and 0xFF).toByte() }
        val pkt = Protocol.encodePacket(
            streamId = Protocol.STREAM_PC_TO_PHONE,
            sessionId = 0x12345678,
            seq = 42,
            flags = Protocol.FLAG_STEREO,
            pcm = pcm
        )
        assertEquals(Protocol.HEADER_BYTES + 960, pkt.size)
        val hdr = Protocol.decodeHeader(pkt)
        assertNotNull(hdr)
        assertEquals(Protocol.STREAM_PC_TO_PHONE, hdr!!.streamId)
        assertEquals(0x12345678, hdr.sessionId)
        assertEquals(42, hdr.seq)
        assertEquals(Protocol.FLAG_STEREO, hdr.flags)
        assertEquals(960, hdr.payloadLen)
    }

    @Test
    fun jitterBufferOrdersAndConceals() {
        val jb = JitterBuffer(jitterMs = 25, packetMs = 10, frameBytes = 4)
        jb.push(0, byteArrayOf(10, 0, 10, 0))
        assertNull(jb.pop())
        jb.push(2, byteArrayOf(20, 0, 20, 0))
        assertArrayEquals(byteArrayOf(10, 0, 10, 0), jb.pop())
        val concealed = jb.pop()
        assertNotNull(concealed)
        assertEquals(4, concealed!!.size)
        assertEquals(1L, jb.droppedPackets)
        assertArrayEquals(byteArrayOf(20, 0, 20, 0), jb.pop())
    }

    @Test
    fun computeRmsLevelHandlesSilenceAndSignal() {
        assertEquals(0f, Protocol.computeRmsLevel(ByteArray(0)), 0.0001f)
        assertEquals(0f, Protocol.computeRmsLevel(ByteArray(8)), 0.0001f)
        val loud = ByteArray(4) { i -> if (i % 2 == 0) 0xFF.toByte() else 0x3F.toByte() }
        val rms = Protocol.computeRmsLevel(loud)
        assertTrue(rms in 0.5f..1.0f)
    }
}
