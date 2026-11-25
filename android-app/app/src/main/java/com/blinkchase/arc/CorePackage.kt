package com.blinkchase.arc

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.ZipInputStream

/** Untrusted archives never write to installed paths before all validation succeeds. */
object CorePackage {
    const val MAX_ARCHIVE = 128L * 1024 * 1024
    const val MAX_LIBRARY = 256L * 1024 * 1024
    internal fun validateId(id: String) {
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,100}"))) { "Invalid core identifier" }
    }
    fun extract(archive: File, coreId: String, output: File) {
        validateId(coreId)
        require(archive.length() in 1..MAX_ARCHIVE) { "Empty or oversized core archive" }
        val aliases = setOf("$coreId.so", coreId.removeSuffix("_libretro_android") + "_libretro_android.so")
        var found = false
        var entries = 0
        var expanded = 0L
        try {
            ZipInputStream(archive.inputStream().buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (++entries > 256) throw IOException("Too many ZIP entries")
                    if (entry.name.contains('\\') || entry.name.startsWith('/') || entry.name.split('/').any { it == ".." })
                        throw IOException("Unsafe ZIP entry")
                    if (!entry.isDirectory && entry.name.substringAfterLast('/') in aliases) {
                        if (found) throw IOException("Duplicate core libraries in ZIP")
                        found = true
                        FileOutputStream(output).use { destination ->
                            val buffer = ByteArray(32768); var total = 0L
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                total += count
                                expanded += count
                                if (total > MAX_LIBRARY || expanded > MAX_LIBRARY) throw IOException("Core library exceeds size limit")
                                destination.write(buffer, 0, count)
                            }
                            destination.fd.sync()
                        }
                    } else if (!entry.isDirectory) {
                        val discard = ByteArray(32768)
                        while (true) {
                            val n = zip.read(discard); if (n < 0) break
                            expanded += n
                            if (expanded > MAX_LIBRARY) throw IOException("Expanded core archive exceeds size limit")
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            if (!found) throw IOException("Archive does not contain the selected core: $coreId.so")
        } catch (failure: Exception) { output.delete(); throw failure }
    }
    fun validateElf(file: File, abi: String, pageSize: Long): String {
        RandomAccessFile(file, "r").use { input ->
            val header = ByteArray(20); input.readFully(header)
            require(header.take(4) == listOf<Byte>(0x7f,0x45,0x4c,0x46) && header[5].toInt() == 1) { "Not a supported ELF library" }
            require(header[16].toInt() == 3 && header[17].toInt() == 0) { "ELF is not a shared library" }
            val machine = (header[18].toInt() and 255) or ((header[19].toInt() and 255) shl 8)
            val expected = when (abi) { "arm64-v8a" -> 2 to 183; "armeabi-v7a" -> 1 to 40; "x86_64" -> 2 to 62; "x86" -> 1 to 3; else -> throw IOException("Unsupported ABI: $abi") }
            require(header[4].toInt() == expected.first && machine == expected.second) { "Core ELF architecture does not match $abi" }
        }
        val audit = NativeLibraryAudit.inspect(file)
        require(pageSize <= 4096 || !audit.contains("not aligned")) { "Core needs rebuilding for this device's $pageSize-byte pages" }
        return audit
    }
}
