package com.turboisland

import com.github.luben.zstd.ZstdInputStream
import java.io.ByteArrayInputStream

object AovCodec {
    private val ZSTD_MAGIC = byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte())

    fun findZstdOffset(data: ByteArray, maxScan: Int = 32): Int {
        val limit = minOf(data.size - 4, maxScan)
        for (i in 0..limit) {
            if (data[i] == ZSTD_MAGIC[0] &&
                data[i + 1] == ZSTD_MAGIC[1] &&
                data[i + 2] == ZSTD_MAGIC[2] &&
                data[i + 3] == ZSTD_MAGIC[3]
            ) {
                return i
            }
        }
        return -1
    }

    fun isPlainMses(data: ByteArray): Boolean =
        data.size >= 140 &&
            data[0] == 'M'.code.toByte() &&
            data[1] == 'S'.code.toByte() &&
            data[2] == 'E'.code.toByte() &&
            data[3] == 'S'.code.toByte()

    fun isPlainZip(data: ByteArray): Boolean =
        data.size >= 4 &&
            data[0] == 0x50.toByte() &&
            data[1] == 0x4B.toByte() &&
            data[2] == 0x03.toByte() &&
            data[3] == 0x04.toByte()

    fun isPlainRoot(data: ByteArray): Boolean =
        data.size >= 12 &&
            data[8] == 'R'.code.toByte() &&
            data[9] == 'O'.code.toByte() &&
            data[10] == 'O'.code.toByte() &&
            data[11] == 'T'.code.toByte()

    fun decompressIfNeeded(raw: ByteArray): ByteArray {
        if (raw.size < 4) return raw
        if (isPlainMses(raw) || isPlainZip(raw) || isPlainRoot(raw)) return raw

        val zOff = findZstdOffset(raw)
        if (zOff >= 0) {
            return runCatching {
                ZstdInputStream(ByteArrayInputStream(raw, zOff, raw.size - zOff)).use { zis ->
                    zis.readBytes()
                }
            }.getOrElse { raw }
        }
        return raw
    }
}
