package dev.privateassistant.casambi

/**
 * One INVOCATION frame of a decrypted Evolution type-7 packet:
 * `flags:u16 opcode:u8 origin:u16 target:u16 age:u16 [originHandle:u8 if flags&0x0200] payload[flags&0x3f]`
 * (all big endian).
 */
class InvocationFrame(
    val flags: Int,
    val opcode: Int,
    val origin: Int,
    val target: Int,
    val age: Int,
    val originHandle: Int?,
    val payload: ByteArray,
    /** Start offset of this frame inside the packet payload. */
    val offset: Int,
) {
    val payloadLength: Int get() = flags and 0x3F
}

internal fun parseInvocationStream(data: ByteArray): List<InvocationFrame> {
    val frames = ArrayList<InvocationFrame>()
    var pos = 0
    fun u16(at: Int) = ((data[at].toInt() and 0xFF) shl 8) or (data[at + 1].toInt() and 0xFF)
    while (data.size - pos >= 9) {
        val frameOffset = pos
        val flags = u16(pos)
        val opcode = data[pos + 2].toInt() and 0xFF
        val origin = u16(pos + 3)
        val target = u16(pos + 5)
        val age = u16(pos + 7)
        pos += 9
        var originHandle: Int? = null
        if (flags and 0x0200 != 0) {
            if (pos >= data.size) break
            originHandle = data[pos].toInt() and 0xFF
            pos += 1
        }
        val payloadLen = flags and 0x3F
        if (pos + payloadLen > data.size) break
        val payload = data.copyOfRange(pos, pos + payloadLen)
        pos += payloadLen
        frames.add(InvocationFrame(flags, opcode, origin, target, age, originHandle, payload, frameOffset))
    }
    return frames
}
