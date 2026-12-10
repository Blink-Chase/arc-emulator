package com.blinkchase.arc

import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

internal enum class SegaMedia(val platform: Platform) {
    SATURN(Platform.SATURN), GENESIS(Platform.GENESIS), DREAMCAST(Platform.DREAMCAST),
    // The existing Genesis family supplies the CD/32X cores and controller layouts.
    SEGA_CD(Platform.GENESIS), SEGA_32X(Platform.GENESIS)
}

internal fun segaHeader(bytes: ByteArray, sectorOffsets: IntArray = intArrayOf(0, 16, 24, 8)): SegaMedia? {
    fun has(offset: Int, text: String): Boolean =
        offset >= 0 && bytes.size >= offset + text.length && text.indices.all { bytes[offset + it] == text[it].code.toByte() }
    for (offset in sectorOffsets) {
        if (has(offset, "SEGA SEGASATURN")) return SegaMedia.SATURN
        if (has(offset, "SEGA SEGAKATANA")) return SegaMedia.DREAMCAST
        if (has(offset, "SEGADISCSYSTEM")) return SegaMedia.SEGA_CD
    }
    return when {
        has(0x100, "SEGA 32X") || has(0x100, "SEGA MEGA DRIVE 32X") ||
            has(0x100, "SEGA GENESIS 32X") || has(0x3c0, "MARS") -> SegaMedia.SEGA_32X
        has(0x100, "SEGA GENESIS") || has(0x100, "SEGA MEGA DRIVE") -> SegaMedia.GENESIS
        else -> null
    }
}

private val sataTitles = setOf("sega rally championship", "sega touring car championship")
internal fun knownSaturnTitle(name: String) = artworkTitle(name).key in sataTitles
private val discExtensions = setOf("bin", "img", "iso", "chd", "cue", "ss", "gdi", "cdi")
internal fun platformFolder(path: String): Platform? {
    val parts = path.replace('\\', '/').split('/', ':').dropLast(1).asReversed()
    return parts.firstNotNullOfOrNull { part ->
        when (part.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")) {
            "segasaturn", "saturn" -> Platform.SATURN
            "segadreamcast", "dreamcast" -> Platform.DREAMCAST
            "segagenesis", "genesis", "segamegadrive", "megadrive" -> Platform.GENESIS
            "sonyplaystation", "ps1", "psx", "playstation" -> Platform.PS1
            "sonyplaystation2", "ps2", "playstation2" -> Platform.PS2
            "nintendogamecube", "gamecube" -> Platform.GAMECUBE
            "nintendowii", "wii" -> Platform.WII
            else -> null
        }
    }
}

private data class CueData(val file: String, val position: Int)
private val cueFileLine = Regex("""(?i)^\s*FILE\s+(?:"([^"]+)"|(\S+))\s+BINARY\s*$""")
private val cueTrackLine = Regex("""(?i)^\s*TRACK\s+\d+\s+(MODE[12]/(?:2048|2336|2352))\s*$""")
private val cueIndexLine = Regex("""(?i)^\s*INDEX\s+01\s+(\d{1,2}):(\d{2}):(\d{2})\s*$""")

private fun cueData(text: String): CueData? {
    var file: String? = null
    var mode: String? = null
    for (line in text.lineSequence()) {
        cueFileLine.matchEntire(line)?.let {
            file = it.groupValues[1].ifEmpty { it.groupValues[2] }.takeIf { name ->
                name.isNotBlank() && '/' !in name && '\\' !in name && ':' !in name && name != ".."
            }
            mode = null
        }
        if (line.trimStart().startsWith("TRACK", true)) mode = cueTrackLine.matchEntire(line)?.groupValues?.get(1)
        val trackMode = mode ?: continue
        val index = cueIndexLine.matchEntire(line) ?: continue
        val (minutes, seconds, frames) = index.groupValues.drop(1).map(String::toInt)
        if (seconds >= 60 || frames >= 75) return null
        val sector = trackMode.substringAfter('/').toInt()
        val offset = when (sector) { 2352 -> if (trackMode.startsWith("MODE2", true)) 24 else 16; 2336 -> 8; else -> 0 }
        val start = ((minutes * 60 + seconds) * 75 + frames) * sector + offset
        return file?.takeIf { start <= 2 * 1024 * 1024 }?.let { CueData(it, start) }
    }
    return null
}

private fun InputStream.advance(count: Int): Boolean {
    var remaining = count.toLong()
    while (remaining > 0) {
        val n = skip(remaining)
        if (n > 0) remaining -= n else if (read() < 0) return false else remaining--
    }
    return true
}

private fun validChdHeader(bytes: ByteArray): Boolean {
    if (bytes.size < 16 || String(bytes, 0, 8, Charsets.US_ASCII) != "MComprHD") return false
    val values = java.nio.ByteBuffer.wrap(bytes, 8, 8)
    val length = values.int
    val version = values.int
    return length == when (version) { 3 -> 120; 4 -> 108; 5 -> 124; else -> -1 } && bytes.size >= length
}

/** Null means this probe has no opinion. UNKNOWN means a recognized but unsupported or conflicting format. */
internal fun detectSegaMedia(fileName: String, path: String, open: () -> InputStream?,
    sibling: (String) -> InputStream?): Platform? {
    val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (ext !in discExtensions && ext !in setOf("md", "gen", "smd", "32x")) return null
    if (ext == "32x") return Platform.GENESIS
    val folder = platformFolder(path)
    try {
        if (ext == "cue") {
            val cue = open()?.use { cueData(String(it.readNBytesCompat(64 * 1024), Charsets.UTF_8)) }
            val data = cue?.let { location -> sibling(location.file)?.use {
                if (it.advance(location.position)) segaHeader(it.readNBytesCompat(512), intArrayOf(0)) else null
            } }
            if (data != null) return data.platform
        } else if (ext in setOf("bin", "img", "iso", "ss", "chd", "md", "gen")) {
            val bytes = open()?.use { it.readNBytesCompat(1024) }
            if (ext == "chd") {
                if (bytes != null && !validChdHeader(bytes)) return Platform.UNKNOWN
                // libchdr codec sources are not linked into Arc's scanner. Use verified CHD metadata
                // and system/known title evidence, never signatures in compressed data.
                if (folder != null && folder != Platform.GENESIS) return folder
                if (bytes != null && knownSaturnTitle(fileName)) return Platform.SATURN
                return Platform.UNKNOWN
            }
            val data = bytes?.let(::segaHeader)
            if (data != null) return data.platform
        }
    } catch (_: java.io.IOException) {
        // Scoped storage or a missing companion may leave only folder/extension evidence.
    } catch (_: SecurityException) { }
    if (ext in setOf("bin", "img", "cue") && folder == Platform.GENESIS) {
        return if (ext == "cue") Platform.UNKNOWN else null
    }
    if (ext in discExtensions && folder != Platform.GENESIS) {
        folder?.let { return it }
        if (knownSaturnTitle(fileName)) return Platform.SATURN
    }
    return null
}

internal fun detectArchiveMember(file: File, path: String): Platform? = try {
    ZipFile(file).use { zip ->
        val found = zip.entries().asSequence().take(512).filterNot { it.isDirectory }.mapNotNull { entry ->
            val name = entry.name.substringAfterLast('/')
            val parent = entry.name.substringBeforeLast('/', "")
            val media = detectSegaMedia(name, "$path/$name", { zip.getInputStream(entry) }) { sibling ->
                val companion = if (parent.isEmpty()) sibling else "$parent/$sibling"
                zip.getEntry(companion)?.let(zip::getInputStream)
            }
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val cartridge = if (ext !in discExtensions && ext != "zip") detectConsolePlatform(name, name, entry.size) else null
            (media ?: cartridge)?.takeUnless { it == Platform.UNKNOWN }
        }.toSet()
        if (found.size > 1) Platform.UNKNOWN else found.singleOrNull()
    }
} catch (_: java.io.IOException) { null }

internal fun detectStreamingArchive(open: () -> InputStream?, path: String): Platform? {
    return try {
    open()?.use { raw ->
        // Limit compressed input and decompressed metadata; no SAF ZIP staging is required.
        val limited = object : java.io.FilterInputStream(raw) {
            var budget = 2 * 1024 * 1024
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (budget <= 0) throw java.io.IOException("ZIP probe limit")
                return super.read(bytes, offset, minOf(length, budget)).also { if (it > 0) budget -= it }
            }
        }
        ZipInputStream(limited).use { zip ->
            var traversal = 2 * 1024 * 1024
            repeat(64) {
                val entry = zip.nextEntry ?: return null
                val name = entry.name.substringAfterLast('/')
                if (!entry.isDirectory) {
                    val bytes = zip.readNBytesCompat(1024)
                    val ext = name.substringAfterLast('.', "").lowercase()
                    val media = detectSegaMedia(name, "$path/$name", { bytes.inputStream() }, { null })
                    if (media != null && media != Platform.UNKNOWN) return media
                    if (ext !in discExtensions && ext != "zip") {
                        val identified = detectConsolePlatform(name, "$path/$name", entry.size)
                        if (identified != Platform.UNKNOWN) return identified
                    }
                    val buffer = ByteArray(8192)
                    traversal -= bytes.size
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        traversal -= n
                        if (traversal <= 0) return null
                    }
                }
            }
            null
        }
    }
    } catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }
}

private fun InputStream.readNBytesCompat(length: Int): ByteArray {
    val result = ByteArray(length)
    var used = 0
    while (used < length) {
        val n = read(result, used, length - used)
        if (n <= 0) break
        used += n
    }
    return if (used == length) result else result.copyOf(used)
}
