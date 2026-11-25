package com.blinkchase.arc

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** Blocking storage work. Call from Dispatchers.IO, never during composition. */
object BiosManager {
    enum class BiosStatus { MISSING, VALID, INVALID, UNVERIFIED }
    data class BiosRequirement(
        val platform: Platform, val fileName: String, val expectedMd5: String,
        val description: String, val isOptional: Boolean = false,
        val sizes: Set<Long> = emptySet(), val relativePath: String = fileName
    )
    // Reference provenance and removed erroneous hashes are recorded in BIOS_REPAIR_REPORT.md.
    val BIOS_REGISTRY = listOf(
        BiosRequirement(Platform.DS, "bios7.bin", "df692a80a5b1bc90728bc3dfc76cd948", "ARM7 BIOS", true, setOf(16384)),
        BiosRequirement(Platform.DS, "bios9.bin", "a392174eb3e572fed6447e956bde4b25", "ARM9 BIOS", true, setOf(4096)),
        BiosRequirement(Platform.DS, "firmware.bin", "", "DS firmware (dump-dependent checksum)", true, setOf(131072, 262144, 524288)),
        BiosRequirement(Platform.PS1, "scph5501.bin", "490f666e1afb15b7362b406ed1cea246", "PS1 North America", sizes = setOf(524288)),
        BiosRequirement(Platform.PS1, "scph5500.bin", "8dd7d5296a650fac7319bce665a6a53c", "PS1 Japan", sizes = setOf(524288)),
        BiosRequirement(Platform.PS1, "scph5502.bin", "32736f17079d0b2b7024407c39bd3050", "PS1 Europe", sizes = setOf(524288)),
        BiosRequirement(Platform.GBA, "gba_bios.bin", "a860e8c0b6d573d191e4ec7db1b1e4f6", "GBA boot ROM (optional with mGBA)", true, setOf(16384)),
        BiosRequirement(Platform.PS2, "scph39001.bin", "", "PS2 BIOS (variant must be checked by core)", sizes = setOf(4194304), relativePath = "pcsx2/bios/scph39001.bin"),
        BiosRequirement(Platform.SATURN, "saturn_bios.bin", "af5828fdff51384f99b3c4926be27762", "Saturn BIOS for Yabause/YabaSanshiro (variants supported)", sizes = setOf(524288)),
        BiosRequirement(Platform.SATURN, "sega_101.bin", "85ec9ca47d8f6807718151cbcca8b964", "Beetle Saturn Japan", sizes = setOf(524288)),
        BiosRequirement(Platform.SATURN, "mpr-17933.bin", "3240872c70984b6cbfda1586cab68dbe", "Beetle Saturn US/Europe", sizes = setOf(524288)),
        BiosRequirement(Platform.SATURN, "saturn_bios.bin", "af5828fdff51384f99b3c4926be27762", "Kronos Saturn BIOS (variants supported)", sizes = setOf(524288), relativePath = "kronos/saturn_bios.bin")
    )
    data class BiosCheckResult(val requirement: BiosRequirement, val status: BiosStatus,
        val actualPath: String? = null, val md5: String = "", val bytes: Long = 0,
        val detail: String = "Not installed", val checked: Boolean = true, val zeroFilled: Boolean = false)
    private data class Stamp(val path: String, val size: Long, val modified: Long, val identity: String)
    private data class Digest(val md5: String, val allZero: Boolean)
    private val hashes = object : LinkedHashMap<Stamp, Digest>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Stamp, Digest>?) = size > 128
    }
    private val snapshots = java.util.concurrent.ConcurrentHashMap<String, List<BiosCheckResult>>()
    internal var hashReads = 0; private set
    private const val MAX_BYTES = 16L * 1024 * 1024
    fun known(storageDir: File): List<BiosCheckResult> = snapshots[storageDir.absolutePath]
        ?: BIOS_REGISTRY.map { BiosCheckResult(it, BiosStatus.UNVERIFIED, detail = "Checking…", checked = false) }
    @Synchronized fun invalidate() { hashes.clear() }
    private fun stamp(file: File): Stamp {
        // stat is available from API 21; inode detects atomic replacements even
        // when a file manager preserves the size and modification timestamp.
        val identity = runCatching {
            val stat = android.system.Os.stat(file.absolutePath)
            "${stat.st_dev}:${stat.st_ino}:${stat.st_ctime}"
        }.getOrDefault("") // JVM tests and unavailable filesystem metadata
        return Stamp(file.canonicalPath, file.length(), file.lastModified(), identity)
    }
    private fun digest(file: File, force: Boolean): Digest {
        val before = stamp(file)
        if (!force) hashes[before]?.let { return it }
        require(before.size <= MAX_BYTES) { "File exceeds BIOS hashing limit" }
        val md5 = MessageDigest.getInstance("MD5")
        var zero = true
        hashReads++
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(32768)
            var total = 0L
            while (true) {
                val count = input.read(buffer); if (count < 0) break
                total += count; require(total <= MAX_BYTES) { "File grew beyond BIOS limit" }
                md5.update(buffer, 0, count)
                if (zero && (0 until count).any { buffer[it] != 0.toByte() }) zero = false
            }
            check(total == before.size && stamp(file) == before) { "File changed during validation; refresh" }
        }
        return Digest(md5.digest().joinToString("") { "%02x".format(it.toInt() and 255) }, zero).also { hashes[before] = it }
    }
    @Synchronized fun calculateFileMd5(file: File): String = digest(file, true).md5
    @Synchronized fun inspect(req: BiosRequirement, file: File, force: Boolean = false): BiosCheckResult {
        if (!file.exists()) return BiosCheckResult(req, BiosStatus.MISSING)
        fun result(status: BiosStatus, detail: String, md5: String = "", zero: Boolean = false) =
            BiosCheckResult(req, status, file.absolutePath, md5, file.length(), detail, zeroFilled = zero)
        if (!file.isFile || !file.canRead()) return result(BiosStatus.UNVERIFIED, "Unreadable file; check storage permission")
        if (file.length() == 0L || (req.sizes.isNotEmpty() && file.length() !in req.sizes))
            return result(BiosStatus.INVALID, "Impossible size for this entry: ${file.length()} bytes; expected ${req.sizes.joinToString()}")
        if (file.length() > MAX_BYTES) return result(BiosStatus.UNVERIFIED, "Too large for automatic BIOS validation")
        return try {
            val d = digest(file, force)
            when {
                d.allZero -> result(BiosStatus.INVALID, "All-zero placeholder, not genuine firmware", d.md5, true)
                req.expectedMd5.isNotEmpty() && d.md5.equals(req.expectedMd5, true) -> result(BiosStatus.VALID, "Matches known supported reference", d.md5)
                else -> result(BiosStatus.UNVERIFIED, "Plausible size; checksum is not a known reference. Compatibility is unverified.", d.md5)
            }
        } catch (e: Exception) { result(BiosStatus.UNVERIFIED, "Unable to validate: ${e.message}") }
    }
    @Synchronized fun scanBiosFiles(storageDir: File, force: Boolean = false): List<BiosCheckResult> {
        val system = File(storageDir, "system")
        // Only actual core lookup locations, never hash arbitrary recursive content.
        val legacy = BIOS_REGISTRY.filter { it.platform == Platform.DS }.mapNotNull {
            val path = "melonds/${it.fileName}"
            if (File(system, path).exists()) it.copy(relativePath = path, description = "Legacy folder; not used by standard DS root lookup") else null
        }
        val entries = BIOS_REGISTRY + legacy
        val declared = entries.map { it.relativePath }.toSet()
        val other = system.listFiles()?.asSequence()?.filter { it.isFile && it.name !in declared && !it.name.startsWith(".") }
            ?.take(256)?.map { file ->
                val req = BiosRequirement(Platform.UNKNOWN, file.name, "", "Other system file; core filename requirements vary", true)
                if (force) inspect(req, file, true) else BiosCheckResult(req, BiosStatus.UNVERIFIED,
                    file.absolutePath, bytes = file.length(), detail = "Not a catalogue path; validate explicitly. A renamed file is not automatically installed for another core.")
            }?.toList().orEmpty()
        return (entries.map { inspect(it, File(system, it.relativePath), force) } + other)
            .also { snapshots[storageDir.absolutePath] = it }
    }
    data class Staged(val file: File, val requirement: BiosRequirement, val result: BiosCheckResult)
    fun stage(privateDir: File, req: BiosRequirement, input: InputStream): Staged = input.use {
        stageOwned(privateDir, req, it)
    }
    private fun stageOwned(privateDir: File, req: BiosRequirement, input: InputStream): Staged {
        privateDir.mkdirs()
        val file = File.createTempFile("bios-", ".stage", privateDir)
        try {
            input.use { source -> FileOutputStream(file).use { out ->
                val buffer = ByteArray(32768); var total = 0L
                while (true) { val n = source.read(buffer); if (n < 0) break
                    total += n; require(total <= MAX_BYTES) { "Import exceeds 16 MiB BIOS limit" }; out.write(buffer, 0, n) }
                out.fd.sync()
            } }
            val result = inspect(req, file, true)
            require(result.status != BiosStatus.INVALID && result.md5.isNotEmpty()) { result.detail }
            return Staged(file, req, result)
        } catch (e: Exception) { file.delete(); throw e }
    }
    @Synchronized fun fingerprint(file: File): String = if (!file.exists()) "missing" else "${stamp(file)}:${digest(file, true).md5}"
    /** Keeps a verified backup before replacing. Same-directory rename is atomic on Android. */
    @Synchronized fun publish(storageDir: File, staged: Staged, expectedTarget: String): File {
        val system = File(storageDir, "system").canonicalFile
        val requested = File(system, staged.requirement.relativePath).absoluteFile
        val target = requested.canonicalFile
        require(target.path.startsWith(system.path + File.separator) && target == requested) { "BIOS destination must be a direct path within the system directory" }
        check(fingerprint(target) == expectedTarget) { "Installed file changed; inspect and confirm again" }
        val checked = inspect(staged.requirement, staged.file, true)
        check(checked.md5 == staged.result.md5 && checked.status != BiosStatus.INVALID) { "Staged file changed" }
        target.parentFile!!.mkdirs()
        val temp = File(target.parentFile, ".arc-bios-${UUID.randomUUID()}.tmp")
        try {
            staged.file.inputStream().use { input -> FileOutputStream(temp).use { out -> input.copyTo(out); out.fd.sync() } }
            check(calculateFileMd5(temp) == staged.result.md5) { "Copy verification failed" }
            if (target.exists()) backup(storageDir, target, false, expectedTarget)
            check(fingerprint(target) == expectedTarget) { "Installed file changed during publishing; original retained" }
            check(temp.renameTo(target)) { "Atomic publish failed; original retained" }
            staged.file.delete(); invalidate()
            return target
        } finally { temp.delete() }
    }
    @Synchronized fun backup(storageDir: File, file: File, remove: Boolean, expected: String? = null): File {
        val root = File(storageDir, "system").canonicalFile
        val originalRoot = File(storageDir, "system").absoluteFile
        val base = if (file.absolutePath.startsWith(originalRoot.path + File.separator)) originalRoot else root
        val relative = file.absoluteFile.relativeTo(base)
        val selected = File(root, relative.path).absoluteFile
        val source = selected.canonicalFile
        require(source.path.startsWith(root.path + File.separator) && source == selected && source.isFile) { "Select a direct BIOS file inside the system directory" }
        val destination = File(storageDir, "backups/bios/${UUID.randomUUID()}-${source.name}")
        destination.parentFile!!.mkdirs()
        val before = fingerprint(source)
        check(expected == null || before == expected) { "File changed; inspect and confirm again" }
        try {
            source.inputStream().use { input -> FileOutputStream(destination).use { out -> input.copyTo(out); out.fd.sync() } }
            check(calculateFileMd5(destination) == calculateFileMd5(source) && fingerprint(source) == before) { "Backup verification failed" }
            if (remove) check(source.delete()) { "Backup saved but original could not be removed" }
            invalidate(); return destination
        } catch (e: Exception) { throw IOException("Backup/removal failed; inspect original and backup: ${e.message}", e) }
    }
}
