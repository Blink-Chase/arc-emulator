package com.blinkchase.arc

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

object DsContentValidation {
    /** Structural checks only, not an assertion of game compatibility or dump authenticity. */
    fun inspect(file: File): String? {
        if (!file.extension.equals("nds", true)) return null
        if (file.length() < 512) return "Invalid Nintendo DS image: header is missing or truncated."
        val header = ByteArray(512)
        file.inputStream().use { input ->
            var read = 0
            while (read < header.size) {
                val n = input.read(header, read, header.size - read)
                if (n < 0) return "Nintendo DS image changed while reading its header."
                read += n
            }
        }
        val bytes = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        for ((offsetAt, lengthAt) in listOf(0x20 to 0x2c, 0x30 to 0x3c)) {
            val offset = bytes.getInt(offsetAt).toLong() and 0xffffffffL
            val length = bytes.getInt(lengthAt).toLong() and 0xffffffffL
            if (length > 0 && (offset < 512 || offset + length > file.length())) {
                return "Invalid Nintendo DS image: executable data lies outside the file. Re-copy or re-import the original image."
            }
        }
        if (bytes.getInt(0x2c) == 0) return "Invalid Nintendo DS image: ARM9 executable data is empty."
        return null
    }
}
