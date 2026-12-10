package com.blinkchase.arc

import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.CRC32

internal const val artworkImageLimit = 6 * 1024 * 1024L

internal fun androidImageFormat(file: File): String? {
    if (file.length() !in 12..artworkImageLimit) return null
    return try {
        val format = RandomAccessFile(file, "r").use { input ->
            when (input.readInt()) {
                0x89504e47.toInt() -> if (pngValidationFailure(file) == null) "png" else return null
                0x52494646 -> {
                    val size = Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL
                    if (size + 8 != input.length() || input.readInt() != 0x57454250) return null
                    "webp"
                }
                else -> {
                    input.seek(0)
                    if (input.readUnsignedShort() != 0xffd8) return null
                    input.seek(input.length() - 2)
                    if (input.readUnsignedShort() != 0xffd9) return null
                    "jpg"
                }
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width !in 1..8192 || height !in 1..8192 || width.toLong() * height > 16_000_000) return null
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                var sample = 1
                while (maxOf(width, height) / sample > 1024) sample *= 2
                decoder.setTargetSampleSize(sample)
                decoder.setOnPartialImageListener { false }
            }.recycle()
        } else {
            val options = BitmapFactory.Options()
            while (maxOf(width, height) / options.inSampleSize.coerceAtLeast(1) > 1024) {
                options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
            }
            BitmapFactory.decodeFile(file.path, options)?.recycle() ?: return null
        }
        format
    } catch (_: IOException) { null } catch (_: RuntimeException) { null }
}

internal fun pngValidationFailure(file: File): String? = DataInputStream(file.inputStream().buffered()).use { input ->
    if (input.readLong() != 0x89504e470d0a1a0aUL.toLong()) return "invalid PNG signature"
    val buffer = ByteArray(8192)
    val type = ByteArray(4)
    var remaining = file.length() - 8
    var first = true
    var imageData = false
    while (remaining >= 12) {
        val length = input.readInt()
        if (length < 0) return "invalid PNG chunk length"
        if (length.toLong() > remaining - 12) return "truncated PNG chunk"
        input.readFully(type)
        val chunk = String(type, Charsets.US_ASCII)
        if (first && (chunk != "IHDR" || length != 13)) return "missing or malformed PNG header"
        first = false
        val crc = CRC32().apply { update(type) }
        var unread = length
        while (unread > 0) {
            val count = minOf(unread, buffer.size)
            input.readFully(buffer, 0, count)
            crc.update(buffer, 0, count)
            unread -= count
        }
        if (crc.value.toInt() != input.readInt()) return "PNG chunk checksum mismatch"
        remaining -= 12 + length
        if (chunk == "IDAT" && length > 0) imageData = true
        if (chunk == "IEND") return when {
            length != 0 -> "invalid PNG end marker"
            remaining != 0L -> "bytes after PNG end marker"
            !imageData -> "missing PNG image data"
            else -> null
        }
    }
    "missing PNG end marker"
}

internal fun artworkValidationFailure(file: File): String {
    if (file.length() == 0L) return "empty image"
    if (file.length() < 12L) return "truncated image header"
    return try {
        RandomAccessFile(file, "r").use { input ->
            when (input.readInt()) {
                0x89504e47.toInt() -> pngValidationFailure(file) ?: "PNG dimensions or decoder rejected image"
                0x52494646 -> {
                    val size = Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL
                    if (input.readInt() != 0x57454250) "unsupported RIFF format"
                    else if (size + 8 != file.length()) "WebP length mismatch"
                    else "WebP dimensions or decoder rejected image"
                }
                else -> {
                    input.seek(0)
                    if (input.readUnsignedShort() != 0xffd8) "unsupported image format"
                    else {
                        input.seek(input.length() - 2)
                        if (input.readUnsignedShort() != 0xffd9) "missing JPEG end marker"
                        else "JPEG dimensions or decoder rejected image"
                    }
                }
            }
        }
    } catch (_: IOException) { "truncated or unreadable image" }
}

internal data class StoredArtwork(
    val reference: String, val provider: ArtworkProvider, val source: String?, val type: String?
)

internal class ArtworkStore(
    val root: File, private val decode: (File) -> String? = ::androidImageFormat
) {
    private data class Stamp(val length: Long, val modified: Long, val valid: Boolean)
    private val validations = object : LinkedHashMap<String, Stamp>(512, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Stamp>?) = size > 512
    }

    fun valid(file: File): Boolean {
        if (!file.isFile || file.length() !in 1..artworkImageLimit) return false
        val length = file.length()
        val modified = file.lastModified()
        synchronized(validations) { validations[file.path] }?.let {
            if (it.length == length && it.modified == modified) return it.valid
        }
        val valid = decode(file) != null
        synchronized(validations) { validations[file.path] = Stamp(length, modified, valid) }
        return valid
    }

    fun commit(temp: File, identity: String, provider: ArtworkProvider, source: String?, type: String?): StoredArtwork? {
        val format = decode(temp) ?: return null
        val name = sha256(identity.toByteArray()) + "-" + temp.inputStream().use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
            digest.digest().hex()
        } + ".$format"
        val dest = File(root, name)
        if (!valid(dest)) {
            RandomAccessFile(temp, "rw").use { it.fd.sync() }
            artworkAtomicReplace(temp, dest)
            synchronized(validations) { validations[dest.path] = Stamp(dest.length(), dest.lastModified(), true) }
        }
        return StoredArtwork(dest.absolutePath, provider, source, type)
    }

    fun removeReplaced(previous: String?, replacement: String) {
        if (previous == null || previous == replacement) return
        val file = File(previous)
        if (file.parentFile == root && managedFilename.matches(file.name)) file.delete()
    }

    companion object {
        private val managedFilename = Regex("[a-f0-9]{64}-[a-f0-9]{64}\\.(png|jpg|webp)")
    }
}

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
private fun sha256(value: ByteArray) = MessageDigest.getInstance("SHA-256").digest(value).hex()
