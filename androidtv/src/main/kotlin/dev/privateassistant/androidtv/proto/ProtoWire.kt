package dev.privateassistant.androidtv.proto

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Thrown when bytes cannot be decoded as protobuf wire format. */
class ProtoException(message: String) : IOException(message)

internal const val WIRE_VARINT = 0
internal const val WIRE_FIXED64 = 1
internal const val WIRE_LEN = 2
internal const val WIRE_FIXED32 = 5

/** Minimal protobuf wire-format writer (varint and length-delimited fields only). */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun toByteArray(): ByteArray = out.toByteArray()

    fun rawVarint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun tag(field: Int, wireType: Int) = rawVarint(((field shl 3) or wireType).toLong())

    /** int32 / enum / bool-as-int: negative values are sign extended to 10 bytes, as protobuf does. */
    fun int32(field: Int, value: Int) {
        tag(field, WIRE_VARINT)
        rawVarint(value.toLong())
    }

    /** uint32: the Int is treated as unsigned. */
    fun uint32(field: Int, value: Int) {
        tag(field, WIRE_VARINT)
        rawVarint(value.toLong() and 0xFFFFFFFFL)
    }

    fun bool(field: Int, value: Boolean) = int32(field, if (value) 1 else 0)

    fun bytes(field: Int, value: ByteArray) {
        tag(field, WIRE_LEN)
        rawVarint(value.size.toLong())
        out.write(value, 0, value.size)
    }

    fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))

    fun message(field: Int, encoded: ByteArray) = bytes(field, encoded)

    // proto3 implicit presence: default values are not written.
    fun int32NonDefault(field: Int, value: Int) { if (value != 0) int32(field, value) }
    fun uint32NonDefault(field: Int, value: Int) { if (value != 0) uint32(field, value) }
    fun boolNonDefault(field: Int, value: Boolean) { if (value) bool(field, true) }
    fun stringNonDefault(field: Int, value: String) { if (value.isNotEmpty()) string(field, value) }
    fun bytesNonDefault(field: Int, value: ByteArray) { if (value.isNotEmpty()) bytes(field, value) }
}

/** Minimal protobuf wire-format reader. Unknown fields can be skipped with [skip]. */
class ProtoReader(private val buf: ByteArray, private var pos: Int = 0, private val end: Int = buf.size) {
    /** Wire type of the field whose tag was returned by the last [nextField] call. */
    var wireType: Int = 0
        private set

    /** Returns the next field number, or 0 at the end of the message. */
    fun nextField(): Int {
        if (pos >= end) return 0
        val tag = readVarint()
        val field = (tag ushr 3).toInt()
        wireType = (tag and 7).toInt()
        if (field == 0) throw ProtoException("Invalid field number 0")
        return field
    }

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            if (pos >= end) throw ProtoException("Truncated varint")
            val b = buf[pos++].toInt()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
        throw ProtoException("Varint too long")
    }

    private fun expect(type: Int) {
        if (wireType != type) throw ProtoException("Unexpected wire type $wireType, expected $type")
    }

    fun readInt32(): Int { expect(WIRE_VARINT); return readVarint().toInt() }
    fun readBool(): Boolean { expect(WIRE_VARINT); return readVarint() != 0L }

    fun readBytes(): ByteArray {
        expect(WIRE_LEN)
        val len = readVarint()
        if (len < 0 || len > end - pos) throw ProtoException("Truncated length-delimited field")
        val out = buf.copyOfRange(pos, pos + len.toInt())
        pos += len.toInt()
        return out
    }

    fun readString(): String = String(readBytes(), Charsets.UTF_8)

    /** Skips the value of the current field. */
    fun skip() {
        when (wireType) {
            WIRE_VARINT -> readVarint()
            WIRE_FIXED64 -> advance(8)
            WIRE_LEN -> { val len = readVarint(); if (len < 0) throw ProtoException("Negative length"); advance(len) }
            WIRE_FIXED32 -> advance(4)
            else -> throw ProtoException("Unsupported wire type $wireType")
        }
    }

    private fun advance(n: Long) {
        if (n > end - pos) throw ProtoException("Truncated field")
        pos += n.toInt()
    }
}

/**
 * Stream framing used by both the pairing and the remote protocol: every message is prefixed
 * with its length as a varint.
 */
object Framing {
    /** Upper bound for a single message; anything bigger is treated as a corrupt stream. */
    const val MAX_MESSAGE_SIZE = 4 * 1024 * 1024

    fun frame(message: ByteArray): ByteArray {
        val w = ProtoWriter()
        w.rawVarint(message.size.toLong())
        return w.toByteArray() + message
    }

    /** Writes one length-prefixed message in a single write call and flushes. */
    fun write(out: OutputStream, message: ByteArray) {
        out.write(frame(message))
        out.flush()
    }

    /**
     * Reads one length-prefixed message, blocking as needed.
     *
     * @return the message body, or null on a clean end of stream before the first byte.
     * @throws EOFException if the stream ends in the middle of a message.
     * @throws ProtoException if the length prefix is corrupt.
     */
    fun read(input: InputStream): ByteArray? {
        var len = 0L
        var shift = 0
        var first = true
        while (true) {
            val b = input.read()
            if (b < 0) {
                if (first) return null
                throw EOFException("Stream ended inside a message length")
            }
            first = false
            len = len or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) break
            shift += 7
            if (shift >= 64) throw ProtoException("Couldn't decode the message length")
        }
        if (len < 0 || len > MAX_MESSAGE_SIZE) throw ProtoException("Unreasonable message length $len")
        val body = ByteArray(len.toInt())
        var off = 0
        while (off < body.size) {
            val n = input.read(body, off, body.size - off)
            if (n < 0) throw EOFException("Stream ended inside a message body")
            off += n
        }
        return body
    }
}
