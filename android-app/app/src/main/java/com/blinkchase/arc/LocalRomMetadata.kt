package com.blinkchase.arc

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.CodingErrorAction
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream
import java.util.zip.ZipFile

private const val nfoLimit = 16 * 1024
private const val zipProbeLimit = 2 * 1024 * 1024
private const val zipEntries = 128
private const val ahoyTapeDigest = "bc8292ac0a5f179cc44a4525b0adbd8fd2a832e24f424e64aa33bf423fdbdce9"

internal data class LocalGameInfo(val filename: String?, val id: Int?, val title: String?, val year: Int?,
    val publisher: String?, val developer: String?, val coding: String?, val language: String?,
    val genre: String?, val videoRegion: String?) {
    val isAhoyNinja get() = id == 9747 && filename.equals("LASTNINJ_09747_01.zip", true) &&
        title.equals("The Last Ninja", true) && year == 1986 && publisher?.contains("Ahoy!", true) == true &&
        coding.equals("Cleveland M. Blakemore", true)
}

internal fun parseLocalGameInfo(bytes: ByteArray): LocalGameInfo? {
    if (bytes.isEmpty() || bytes.size > nfoLimit || 0.toByte() in bytes) return null
    val text = runCatching { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString() }.getOrElse {
        String(bytes, charset("windows-1252"))
    }.removePrefix("\uFEFF")
    val fields = linkedMapOf<String, String>()
    for (line in text.lineSequence().take(240)) {
        val label = line.substringBefore(':').trim().lowercase(Locale.ROOT)
        if (label !in setOf("filename", "unique-id", "name", "published", "developer", "coding", "language", "genre", "pal/ntsc", "region")) continue
        val value = line.substringAfter(':', "").trim().take(180).takeIf { it.isNotEmpty() && it.none(Char::isISOControl) } ?: continue
        if (fields[label]?.let { it != value } == true) return null
        fields[label] = value
    }
    val published = fields["published"].orEmpty()
    val title = fields["name"]?.let { if (it.endsWith(", The", true)) "The ${it.dropLast(5)}" else it }
    if (title == null && fields["filename"] == null) return null
    return LocalGameInfo(fields["filename"]?.replace('\\', '/')?.substringAfterLast('/'), fields["unique-id"]?.toIntOrNull(),
        title, published.take(4).toIntOrNull(), published.dropWhile(Char::isDigit).trim().ifEmpty { null },
        fields["developer"], fields["coding"], fields["language"], fields["genre"], fields["pal/ntsc"] ?: fields["region"])
}

internal data class LocalRomMetadata(val platform: Platform? = null, val info: LocalGameInfo? = null,
    val memberName: String? = null, val n64: N64ArtworkHeader? = null, val ahoyNinja: Boolean = false,
    val ambiguous: Boolean = false)

private fun InputStream.prefix(limit: Int): ByteArray {
    val result = ByteArray(limit)
    var position = 0
    while (position < limit) {
        val count = read(result, position, limit - position)
        if (count <= 0) break
        position += count
    }
    return result.copyOf(position)
}

private fun examineMember(name: String, size: Long, stream: InputStream): LocalRomMetadata? {
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (extension !in setOf("crt", "t64", "d64", "d71", "d81", "g64", "tap", "adf", "adz", "ipf", "lha", "n64", "v64", "z64")) return null
    val bytes = stream.prefix(64)
    val header = String(bytes, Charsets.ISO_8859_1)
    val n64 = if (extension in setOf("n64", "v64", "z64")) readN64ArtworkHeader(bytes.inputStream()) else null
    val platform = when {
        n64 != null -> Platform.N64
        extension == "crt" && header.startsWith("C64 CARTRIDGE   ") -> Platform.C64
        extension == "t64" && (header.startsWith("C64 tape image file") || header.startsWith("C64S tape image file")) -> Platform.C64
        extension == "tap" && header.startsWith("C64-TAPE-RAW") -> Platform.C64
        extension == "g64" && header.startsWith("GCR-1541") -> Platform.C64
        extension == "d64" && size in setOf(174848L, 175531L, 196608L, 197376L) -> Platform.C64
        extension == "d71" && size in setOf(349696L, 351062L) -> Platform.C64
        extension == "d81" && size in setOf(819200L, 822400L) -> Platform.C64
        extension == "adf" && (header.startsWith("DOS") || size in setOf(901120L, 1802240L)) -> Platform.AMIGA
        extension == "ipf" && header.startsWith("CAPS") -> Platform.AMIGA
        extension == "lha" && header.drop(2).startsWith("-lh") -> Platform.AMIGA
        extension == "adz" && bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte() -> Platform.AMIGA
        else -> return null
    }
    // Verified against the supplied GameBase64 archive. This identifies its extracted tape, even if renamed.
    val ahoy = extension == "t64" && size == 3174L && platform == Platform.C64 &&
        MessageDigest.getInstance("SHA-256").digest(bytes + stream.prefix(3175 - bytes.size)).hex() == ahoyTapeDigest
    return LocalRomMetadata(platform, memberName = name, n64 = n64, ahoyNinja = ahoy)
}

internal fun localRomMetadata(name: String, size: Long, file: File? = null,
    open: () -> InputStream? = { file?.inputStream() }, openSibling: (String) -> InputStream? = { null }): LocalRomMetadata {
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (extension !in setOf("zip", "crt", "t64", "d64", "d71", "d81", "g64", "tap", "adf", "adz", "ipf", "lha", "n64", "v64", "z64")) return LocalRomMetadata()
    fun info(candidate: InputStream?): LocalGameInfo? = candidate?.use { parseLocalGameInfo(it.prefix(nfoLimit + 1)) }
    val adjacent = try { sequenceOf("nfo", "txt").mapNotNull { extension ->
        info(openSibling("${name.substringBeforeLast('.')}.$extension"))
    }.firstOrNull() }
        catch (_: IOException) { null } catch (_: SecurityException) { null }
    val metadata = try {
        when {
            extension != "zip" -> open()?.use { examineMember(name, size, it) }
            file != null -> ZipFile(file).use { zip ->
                if (zip.size() > zipEntries) return@use null
                val candidates = mutableListOf<LocalRomMetadata>()
                val notes = mutableListOf<LocalGameInfo>()
                for (entry in zip.entries().asSequence().filterNot { it.isDirectory }) {
                    val leaf = entry.name.substringAfterLast('/')
                    if (leaf.endsWith(".nfo", true)) {
                        if (notes.size < 8 && entry.size in 1..nfoLimit.toLong()) info(zip.getInputStream(entry))?.let(notes::add)
                    } else zip.getInputStream(entry).use { examineMember(leaf, entry.size, it) }?.let(candidates::add)
                }
                mergeArchiveEvidence(name, candidates, notes)
            }
            else -> open()?.use { raw ->
                ZipInputStream(raw).use archive@ { zip ->
                    var left = zipProbeLimit
                    val remainder = ByteArray(8192)
                    val candidates = mutableListOf<LocalRomMetadata>()
                    val notes = mutableListOf<LocalGameInfo>()
                    repeat(zipEntries) {
                        val entry = zip.nextEntry ?: return@archive mergeArchiveEvidence(name, candidates, notes)
                        if (entry.isDirectory) return@repeat
                        val leaf = entry.name.substringAfterLast('/')
                        if (entry.size > left) return@archive null
                        val data = zip.prefix(minOf(left + 1, if (leaf.endsWith(".nfo", true)) nfoLimit + 1 else 3175))
                        var actualLength = data.size
                        while (actualLength <= left) {
                            val read = zip.read(remainder, 0, minOf(remainder.size, left - actualLength + 1))
                            if (read <= 0) break
                            actualLength += read
                        }
                        left -= actualLength
                        if (left < 0) return@archive null
                        if (leaf.endsWith(".nfo", true)) {
                            if (notes.size < 8) parseLocalGameInfo(data)?.let(notes::add)
                        } else examineMember(leaf, actualLength.toLong(), data.inputStream())?.let(candidates::add)
                    }
                    null
                }
            }
        }
    } catch (_: IOException) { null } catch (_: SecurityException) { null }
    val associated = adjacent?.takeIf { it.filename.equals(name, true) || it.filename.equals(metadata?.memberName, true) }
    return (metadata ?: LocalRomMetadata()).let { it.copy(info = it.info ?: associated) }
}

private fun mergeArchiveEvidence(name: String, members: List<LocalRomMetadata>, notes: List<LocalGameInfo>): LocalRomMetadata? {
    val platforms = members.mapNotNull { it.platform }.distinct()
    if (platforms.size > 1) return LocalRomMetadata(ambiguous = true)
    val platform = platforms.singleOrNull() ?: return null
    val single = members.singleOrNull()
    val associated = notes.filter { it.filename.equals(name, true) || it.filename.equals(single?.memberName, true) }
        .distinct().singleOrNull()
    return (single ?: LocalRomMetadata(platform)).copy(info = associated)
}
