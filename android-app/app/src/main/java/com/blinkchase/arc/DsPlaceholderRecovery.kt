package com.blinkchase.arc

import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** A user-confirmed repair for proven zero placeholders, never for unknown dumps. */
object DsPlaceholderRecovery {
    data class Candidate(val relativePath: String, val fingerprint: String)
    private val preferredOrder = listOf("bios9.bin", "bios7.bin", "firmware.bin")
    
    fun find(storageDir: File): List<Candidate> = BiosManager.BIOS_REGISTRY
        .filter { it.platform == Platform.DS }.mapNotNull { req ->
            val file = File(storageDir, "system/${req.relativePath}")
            val result = BiosManager.inspect(req, file)
            if (result.zeroFilled) Candidate(req.relativePath, BiosManager.fingerprint(file)) else null
        }.sortedBy { candidate ->
            preferredOrder.indexOf(candidate.relativePath).takeIf { it >= 0 } ?: Int.MAX_VALUE
        }

    fun backUpAndRemove(storageDir: File, confirmed: List<Candidate>, cacheDir: File? = null) {
        require(confirmed.isNotEmpty() && confirmed.size <= 3 && confirmed.distinctBy { it.relativePath }.size == confirmed.size)
        val valid = BiosManager.BIOS_REGISTRY.filter { it.platform == Platform.DS }.associateBy { it.relativePath }
        for (entry in confirmed) {
            val req = valid[entry.relativePath] ?: error("Unsupported recovery file")
            val file = File(storageDir, "system/${entry.relativePath}")
            check(BiosManager.fingerprint(file) == entry.fingerprint && BiosManager.inspect(req, file, true).zeroFilled) {
                "System file changed; inspect and confirm again"
            }
        }
        val quarantineDir = cacheDir?.let { File(it, "ds-placeholder-quarantine") } ?: File(storageDir, "cache/ds-placeholder-quarantine")
        quarantineDir.mkdirs()
        for (entry in confirmed) {
            val file = File(storageDir, "system/${entry.relativePath}")
            val destination = File(quarantineDir, "${UUID.randomUUID()}-${file.name}")
            file.inputStream().use { input -> FileOutputStream(destination).use { out -> input.copyTo(out); out.fd.sync() } }
            check(BiosManager.calculateFileMd5(destination) == BiosManager.calculateFileMd5(file) && BiosManager.fingerprint(file) == entry.fingerprint) {
                "Backup verification failed"
            }
            check(file.delete()) { "Backup saved but original could not be removed" }
            check(!file.exists()) { "Original file confirmed absent" }
        }
        BiosManager.invalidate()
    }

    fun cleanupQuarantine(cacheDir: File? = null, storageDir: File? = null) {
        runCatching {
            val quarantineDir = cacheDir?.let { File(it, "ds-placeholder-quarantine") } ?: storageDir?.let { File(it, "cache/ds-placeholder-quarantine") }
            quarantineDir?.deleteRecursively()
        }
    }
}
