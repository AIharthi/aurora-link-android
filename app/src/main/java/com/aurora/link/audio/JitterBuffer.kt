package com.aurora.link.audio

import java.util.TreeMap

class JitterBuffer(
    jitterMs: Int,
    packetMs: Int,
    frameBytes: Int
) {
    private val packets = TreeMap<Int, ByteArray>()
    private var nextSeq: Int? = null
    private val targetPackets = (jitterMs / packetMs.coerceAtLeast(1)).coerceIn(2, 16)
    private val maxPackets = targetPackets * 3 + 4
    private var primed = false
    private var lastGood = ByteArray(frameBytes)
    var droppedPackets: Long = 0
        private set

    fun push(seq: Int, pcm: ByteArray) {
        val expected = nextSeq
        if (expected != null && (seq - expected) < -1000) {
            droppedPackets++
            return
        }
        packets[seq] = pcm
        while (packets.size > maxPackets) {
            val first = packets.firstKey()
            packets.remove(first)
            nextSeq = first + 1
            droppedPackets++
        }
        if (!primed && packets.size >= targetPackets) {
            primed = true
            if (nextSeq == null) {
                nextSeq = packets.firstKey()
            }
        }
    }

    fun pop(): ByteArray? {
        if (!primed) return null
        val expected = nextSeq ?: return null
        val hit = packets.remove(expected)
        if (hit != null) {
            nextSeq = expected + 1
            lastGood = hit.copyOf()
            return hit
        }
        // Concealment fade
        nextSeq = expected + 1
        droppedPackets++
        var i = 0
        while (i + 1 < lastGood.size) {
            val lo = lastGood[i].toInt() and 0xFF
            val hi = lastGood[i + 1].toInt()
            val s = ((hi shl 8) or lo).toShort().toInt()
            val faded = ((s * 3) / 4).toShort()
            lastGood[i] = (faded.toInt() and 0xFF).toByte()
            lastGood[i + 1] = ((faded.toInt() shr 8) and 0xFF).toByte()
            i += 2
        }
        if (packets.isEmpty()) {
            primed = false
            nextSeq = null
        }
        return lastGood.copyOf()
    }

    fun pendingCount(): Int = packets.size
}
