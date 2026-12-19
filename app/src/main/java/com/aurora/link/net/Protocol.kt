package com.aurora.link.net

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object Protocol {
    const val STREAM_PC_TO_PHONE: Byte = 1
    const val STREAM_PHONE_MIC_TO_PC: Byte = 2
    const val STREAM_PHONE_MEDIA_TO_PC: Byte = 3

    const val FLAG_STEREO: Int = 1 shl 0
    const val HEADER_BYTES = 16
    const val MAX_PAYLOAD_BYTES = 1400

    data class AudioHeader(
        val streamId: Byte,
        val sessionId: Int,
        val seq: Int,
        val flags: Int,
        val payloadLen: Int
    )

    fun encodePacket(
        streamId: Byte,
        sessionId: Int,
        seq: Int,
        flags: Int,
        pcm: ByteArray,
        pcmLen: Int = pcm.size
    ): ByteArray {
        val out = ByteArray(HEADER_BYTES + pcmLen)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        bb.put('A'.code.toByte())
        bb.put('L'.code.toByte())
        bb.put(1.toByte())
        bb.put(streamId)
        bb.putInt(sessionId)
        bb.putInt(seq)
        bb.putShort(flags.toShort())
        bb.putShort(pcmLen.toShort())
        System.arraycopy(pcm, 0, out, HEADER_BYTES, pcmLen)
        return out
    }

    fun decodeHeader(pkt: ByteArray, len: Int = pkt.size): AudioHeader? {
        if (len < HEADER_BYTES) return null
        if (pkt[0] != 'A'.code.toByte() || pkt[1] != 'L'.code.toByte() || pkt[2] != 1.toByte()) {
            return null
        }
        val bb = ByteBuffer.wrap(pkt, 0, HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
        bb.position(3)
        val streamId = bb.get()
        val sessionId = bb.int
        val seq = bb.int
        val flags = bb.short.toInt() and 0xFFFF
        val payloadLen = bb.short.toInt() and 0xFFFF
        if (payloadLen > MAX_PAYLOAD_BYTES || len < HEADER_BYTES + payloadLen) return null
        return AudioHeader(streamId, sessionId, seq, flags, payloadLen)
    }

    fun buildHelloJson(deviceId: String, deviceName: String, pin: String): String =
        JSONObject()
            .put("type", "hello")
            .put("deviceId", deviceId)
            .put("deviceName", deviceName)
            .put("pin", pin)
            .toString()

    fun buildUdpPortJson(port: Int): String =
        JSONObject()
            .put("type", "udp_port")
            .put("port", port)
            .toString()

    fun buildConfigJson(pcToPhone: Boolean, phoneMicToPc: Boolean, phoneMediaToPc: Boolean): String =
        JSONObject()
            .put("type", "config")
            .put("pcToPhone", pcToPhone)
            .put("phoneMicToPc", phoneMicToPc)
            .put("phoneMediaToPc", phoneMediaToPc)
            .toString()

    fun buildPingJson(ts: Long): String =
        JSONObject().put("type", "ping").put("ts", ts).toString()

    fun buildPongJson(ts: Long): String =
        JSONObject().put("type", "pong").put("ts", ts).toString()

    fun computeRmsLevel(pcm: ByteArray, len: Int = pcm.size): Float {
        if (len < 2) return 0f
        var sumSq = 0.0
        var count = 0
        var i = 0
        while (i + 1 < len) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSq += sample * sample
            count++
            i += 2
        }
        if (count == 0) return 0f
        return (sqrt(sumSq / count) * 2.2).coerceIn(0.0, 1.0).toFloat()
    }
}
