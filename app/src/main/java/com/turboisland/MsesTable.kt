package com.turboisland

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MsesTable(
    val header: ByteArray,
    val records: MutableList<ByteArray>
) {
    fun toBytes(): ByteArray {
        val hdr = header.copyOf()
        writeIntLE(hdr, 12, records.size)
        val out = ByteArrayOutputStream(hdr.size + records.sumOf { it.size + 4 })
        out.write(hdr)
        val lenBuf = ByteArray(4)
        for (rec in records) {
            writeIntLE(lenBuf, 0, rec.size)
            out.write(lenBuf)
            out.write(rec)
        }
        return out.toByteArray()
    }

    companion object {
        fun parse(rawInput: ByteArray): MsesTable? {
            val data = AovCodec.decompressIfNeeded(rawInput)
            if (!AovCodec.isPlainMses(data)) return null
            val dataStart = readIntLE(data, 0x84)
            if (dataStart < 136 || dataStart > data.size) return null

            val header = data.copyOfRange(0, dataStart)
            val records = mutableListOf<ByteArray>()
            var pos = dataStart
            while (pos + 4 <= data.size) {
                val rlen = readIntLE(data, pos)
                if (rlen <= 0 || pos + 4 + rlen > data.size) break
                records.add(data.copyOfRange(pos + 4, pos + 4 + rlen))
                pos += 4 + rlen
            }
            if (records.isEmpty()) return null
            return MsesTable(header, records)
        }

        fun readIntLE(buf: ByteArray, offset: Int): Int {
            if (offset < 0 || offset + 4 > buf.size) return 0
            return ByteBuffer.wrap(buf, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int
        }

        fun writeIntLE(buf: ByteArray, offset: Int, value: Int) {
            if (offset < 0 || offset + 4 > buf.size) return
            ByteBuffer.wrap(buf, offset, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(value)
        }

        fun readAsciiStringAt(buf: ByteArray, lenOffset: Int): Pair<String, Int>? {
            if (lenOffset < 0 || lenOffset + 4 > buf.size) return null
            val strLen = readIntLE(buf, lenOffset)
            if (strLen < 0 || strLen > 512 || lenOffset + 4 + strLen > buf.size) return null
            var realEnd = lenOffset + 4 + strLen
            while (realEnd > lenOffset + 4 && buf[realEnd - 1] == 0.toByte()) {
                realEnd--
            }
            val text = String(buf, lenOffset + 4, realEnd - (lenOffset + 4), Charsets.UTF_8)
            return text to (lenOffset + 4 + strLen)
        }
    }
}
