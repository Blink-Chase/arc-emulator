package com.blinkchase.arc

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object NativeLibraryAudit {
    fun inspect(file: File): String = RandomAccessFile(file, "r").use { input ->
        require(input.length() >= 64) { "Truncated ELF" }
        val header = ByteArray(64).also(input::readFully)
        require(header.take(4) == listOf<Byte>(0x7f, 0x45, 0x4c, 0x46)) { "Not ELF" }
        require(header[5].toInt() == 1) { "Unsupported ELF endianness" }
        val is64 = header[4].toInt() == 2
        require(is64 || header[4].toInt() == 1) { "Unsupported ELF class" }
        val h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val machine = h.getShort(18).toInt() and 65535
        val offset = if (is64) h.getLong(32) else h.getInt(28).toLong() and 0xffffffffL
        val entrySize = h.getShort(if (is64) 54 else 42).toInt() and 65535
        val count = h.getShort(if (is64) 56 else 44).toInt() and 65535
        require(count in 1..512 && entrySize in (if (is64) 56 else 32)..1024 && offset >= 0 &&
            offset + entrySize.toLong() * count <= input.length()) { "Invalid ELF program headers" }
        val alignments = mutableListOf<Long>()
        var aligned = true
        repeat(count) { index ->
            input.seek(offset + index * entrySize)
            val p = ByteBuffer.wrap(ByteArray(entrySize).also(input::readFully)).order(ByteOrder.LITTLE_ENDIAN)
            if (p.getInt(0) == 1) {
                val alignment = if (is64) p.getLong(48) else p.getInt(28).toLong() and 0xffffffffL
                val fileOffset = if (is64) p.getLong(8) else p.getInt(4).toLong() and 0xffffffffL
                val address = if (is64) p.getLong(16) else p.getInt(8).toLong() and 0xffffffffL
                alignments += alignment
                aligned = aligned && alignment >= 16384 && fileOffset % 16384 == address % 16384
            }
        }
        require(alignments.isNotEmpty()) { "No ELF load segments" }
        "${when(machine) { 183 -> "ARM64"; 62 -> "x86-64"; 40 -> "ARM"; 3 -> "x86"; else -> "machine $machine" }}; " +
            "${if(is64) 64 else 32}-bit; LOAD align=${alignments.joinToString()}; " +
            "16 KiB ELF ${if(aligned) "aligned (runtime/JIT compatibility unverified)" else "not aligned; rebuild required for native 16 KiB support"}"
    }
}
