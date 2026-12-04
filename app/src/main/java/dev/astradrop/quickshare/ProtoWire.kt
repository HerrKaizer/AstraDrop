package dev.astradrop.quickshare

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Minimal, dependency-free Protobuf wire-format encoder for Quick Share / Nearby Connections frames.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun varint(field: Int, value: Long) {
        writeRawVarint(((field.toLong() shl 3) or 0L))
        writeRawVarint(value)
    }

    fun int32(field: Int, value: Int) {
        // Proto2/proto3 int32/enum wire encoding sign-extends negative 32-bit values to 64-bit varint.
        varint(field, value.toLong())
    }

    fun bool(field: Int, value: Boolean) {
        varint(field, if (value) 1L else 0L)
    }

    fun bytes(field: Int, value: ByteArray) {
        writeRawVarint(((field.toLong() shl 3) or 2L))
        writeRawVarint(value.size.toLong())
        out.write(value)
    }

    fun string(field: Int, value: String) {
        bytes(field, value.toByteArray(StandardCharsets.UTF_8))
    }

    fun msg(field: Int, block: ProtoWriter.() -> Unit) {
        val sub = ProtoWriter()
        sub.block()
        bytes(field, sub.toByteArray())
    }

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun writeRawVarint(value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
    }
}

/**
 * Minimal Protobuf wire-format decoder supporting varint, 64-bit, length-delimited, and 32-bit fields.
 */
class ProtoReader(
    private val data: ByteArray,
    private val start: Int = 0,
    private val end: Int = data.size,
) {
    private var pos = start

    fun nextTag(): Int {
        if (pos >= end) return 0
        val tag = readRawVarint().toInt()
        if (tag ushr 3 == 0) throw IllegalArgumentException("Invalid protobuf field 0")
        return tag
    }

    fun field(tag: Int): Int = tag ushr 3

    fun wire(tag: Int): Int = tag and 0x07

    fun readVarint(): Long = readRawVarint()

    fun readInt32(): Int = readRawVarint().toInt()

    fun readBool(): Boolean = readRawVarint() != 0L

    fun readBytes(): ByteArray {
        val len = readRawVarint().toInt()
        if (len < 0 || len > end - pos) throw IllegalArgumentException("Truncated length-delimited field: $len")
        val copy = data.copyOfRange(pos, pos + len)
        pos += len
        return copy
    }

    fun readString(): String = String(readBytes(), StandardCharsets.UTF_8)

    fun readSub(): ProtoReader {
        val len = readRawVarint().toInt()
        if (len < 0 || len > end - pos) throw IllegalArgumentException("Truncated submessage: $len")
        val sub = ProtoReader(data, pos, pos + len)
        pos += len
        return sub
    }

    fun skip(wireType: Int) {
        when (wireType) {
            0 -> readRawVarint()
            1 -> advance(8)
            2 -> {
                val len = readRawVarint().toInt()
                if (len < 0) throw IllegalArgumentException("Negative protobuf length: $len")
                advance(len)
            }
            5 -> advance(4)
            else -> throw IllegalArgumentException("Unsupported protobuf wire type: $wireType")
        }
    }

    private fun advance(count: Int) {
        if (count < 0 || count > end - pos) throw IllegalArgumentException("Unexpected end of protobuf stream")
        pos += count
    }

    private fun readRawVarint(): Long {
        var shift = 0
        var result = 0L
        while (shift < 64) {
            if (pos >= end) throw IllegalArgumentException("Truncated varint")
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        throw IllegalArgumentException("Malformed varint")
    }
}
