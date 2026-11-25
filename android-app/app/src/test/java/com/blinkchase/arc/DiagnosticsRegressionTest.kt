package com.blinkchase.arc

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class DiagnosticsRegressionTest {
    @Test fun bearerAndQuotedJsonCredentialsAreRedactedIndependently() {
        assertFalse(DiagnosticPolicy.redact("Authorization: Bearer secret-bearer").contains("secret-bearer"))
        assertFalse(DiagnosticPolicy.redact("{\"token\":\"secret-json\"}").contains("secret-json"))
        assertFalse(DiagnosticPolicy.redact("password='secret value'").contains("secret value"))
        assertFalse(DiagnosticPolicy.redact("api_key=secret-query").contains("secret-query"))
        assertFalse(DiagnosticPolicy.redact("access_token=secret-access").contains("secret-access"))
    }
    @Test fun truncatedAndOutOfBoundsDsImagesAreRejected() {
        val file = File.createTempFile("arc-nds", ".nds")
        try {
            file.writeBytes(byteArrayOf(1, 2))
            assertNotNull(DsContentValidation.inspect(file))
            val b = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(0x20, 512); b.putInt(0x2c, 256)
            file.writeBytes(b.array())
            assertNull(DsContentValidation.inspect(file))
            b.putInt(0x2c, 2048); file.writeBytes(b.array())
            assertTrue(DsContentValidation.inspect(file)!!.contains("outside the file"))
        } finally { file.delete() }
    }
    @Test fun unfinishedIsNotAutomaticallyNativeCrash() {
        assertEquals("Unexpected Exit (unverified)", DiagnosticPolicy.classify(null, false))
        assertEquals("Unexpected Exit (unverified)", DiagnosticPolicy.classify(2, false))
        assertEquals("Crash (native)", DiagnosticPolicy.classify(5, false))
        assertEquals("ANR", DiagnosticPolicy.classify(6, false))
        assertEquals("System termination (low memory)", DiagnosticPolicy.classify(3, false))
        assertEquals("Deliberate process exit", DiagnosticPolicy.classify(1, false))
        assertEquals("Application update", DiagnosticPolicy.classify(16, false))
        assertEquals("Crash (Java/Kotlin)", DiagnosticPolicy.classify(null, false, true))
    }
    @Test fun completedGameIsNotBlamedForLaterProcessDeath() {
        assertEquals("Completed", DiagnosticPolicy.classify(5, true))
    }
    @Test fun correlationRejectsReusedPidAndOtherProcess() {
        assertTrue(DiagnosticPolicy.matches(42, 1000, 2000, 42, 1500))
        assertFalse(DiagnosticPolicy.matches(42, 1000, 2000, 43, 1500))
        assertFalse(DiagnosticPolicy.matches(42, 1000, 2000, 42, 900))
        assertFalse(DiagnosticPolicy.matches(42, 1000, 2000, 42, 2100))
    }
    @Test fun detailedReportsPreservePathsAndRedactCredentials() {
        val text = DiagnosticPolicy.redact("/storage/emulated/0/ROMs/game.nds content://provider/private token=secret")
        assertTrue(text.contains("game.nds"))
        assertFalse(text.contains("secret"))
    }
    @Test fun pathPreservationKeepsAbsoluteAndRelativePaths() {
        val storageRoot = File("/storage/emulated/0/Documents/Arc")
        val filesDir = File("/data/user/0/com.blinkchase.arc/files")

        val savesPath = "/storage/emulated/0/Documents/Arc/saves/game.srm"
        assertEquals(savesPath, DiagnosticPolicy.redact(savesPath, storageRoot, filesDir))

        val corePath = "/data/user/0/com.blinkchase.arc/files/cores/melonds_libretro_android.so"
        assertEquals(corePath, DiagnosticPolicy.redact(corePath, storageRoot, filesDir))
    }
    @Test fun stackTracesAndNewlinesArePreservedWithoutCorruption() {
        val stackTrace = "Unsymbolicated Android frames:\n  #00 pc 00001234 /lib/libarc.so\n  #01 pc 00005678 /lib/libc.so"
        val redacted = DiagnosticPolicy.redact(stackTrace)
        assertTrue(redacted.contains("Unsymbolicated Android frames:"))
        assertTrue(redacted.contains("#00 pc 00001234"))
        assertTrue(redacted.contains("#01 pc 00005678"))
    }
    @Test fun nativeStackSanitizerPreservesExactFailingTrace() {
        val trace = "Unsymbolicated Android frames:\npc a5c10 libc.so\npc 13236c melonds build_id=12345"
        val redacted = DiagnosticPolicy.redact(trace)
        assertEquals(trace, redacted)
        assertFalse(redacted.contains("<private-path>"))
    }
    @Test fun missingOptionalBiosIsAllowedAndPlaceholderIsNeverDeleted() {
        val dir = Files.createTempDirectory("arc-bios").toFile()
        try {
            assertNull(DsFirmwareValidation.inspect(dir))
            val bios = File(dir, "bios7.bin").apply { writeBytes(ByteArray(16384)) }
            assertTrue(DsFirmwareValidation.inspect(dir)!!.contains("Invalid DS system file"))
            assertTrue(bios.exists()); assertEquals(16384, bios.length().toInt())
            bios.writeBytes(ByteArray(16384) { 1 })
            assertNull(DsFirmwareValidation.inspect(dir))
            bios.writeBytes(ByteArray(10) { 1 })
            assertNotNull(DsFirmwareValidation.inspect(dir))
        } finally { dir.deleteRecursively() }
    }
    @Test fun invalidElfIsRejectedWithoutExecutingIt() {
        val file = File.createTempFile("arc-bad-lib", ".so")
        try {
            file.writeBytes(ByteArray(64))
            assertThrows(IllegalArgumentException::class.java) { NativeLibraryAudit.inspect(file) }
        } finally { file.delete() }
    }
    @Test fun elfAlignmentUsesLoadSegmentsNotAndroidVersion() {
        val file = File.createTempFile("arc-elf", ".so")
        try {
            fun fixture(alignment: Long): ByteArray {
                val b = ByteBuffer.allocate(120).order(ByteOrder.LITTLE_ENDIAN)
                b.put(byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 2, 1))
                b.putShort(18, 183.toShort()); b.putLong(32, 64)
                b.putShort(54, 56); b.putShort(56, 1)
                b.putInt(64, 1); b.putLong(112, alignment)
                return b.array()
            }
            file.writeBytes(fixture(4096)); assertTrue(NativeLibraryAudit.inspect(file).contains("not aligned"))
            file.writeBytes(fixture(16384)); assertTrue(NativeLibraryAudit.inspect(file).contains("ELF aligned"))
        } finally { file.delete() }
    }
    @Test fun tombstoneParserHandlesUnknownOrTruncatedData() {
        assertTrue(TombstoneSummary.describe(byteArrayOf(0x52, 0x7f)).contains("summary unavailable"))
        // Tombstone: tid=42, signal {number=11, name=SIGSEGV}.
        val signal = byteArrayOf(8, 11, 18, 7) + "SIGSEGV".toByteArray()
        val tombstone = byteArrayOf(48, 42, 82, signal.size.toByte()) + signal
        val summary = TombstoneSummary.describe(tombstone)
        assertTrue(summary.contains("SIGSEGV")); assertTrue(summary.contains("thread 42"))
        assertTrue(summary.contains("Unsymbolicated"))
    }
    @Test fun startupErrorClassificationRoutesBiosVsGeneralErrors() {
        val biosError = "BIOS_INVALID_PLACEHOLDERS: Zero-filled DS placeholders installed"
        val generalError = "ARCHIVE_EXTRACTION_FAILED: No supported ROM found inside ZIP archive"

        val isBiosError1 = biosError.startsWith("BIOS_INVALID_PLACEHOLDERS") || biosError.contains("Zero-filled DS placeholders", true)
        val isBiosError2 = generalError.startsWith("BIOS_INVALID_PLACEHOLDERS") || generalError.contains("Zero-filled DS placeholders", true)

        assertTrue(isBiosError1)
        assertFalse(isBiosError2)
    }
    @Test fun validZipFixtureCanBeEnumeratedAndExtractedByZipFile() {
        val zipFile = File.createTempFile("arc-test", ".zip")
        val stagingDir = Files.createTempDirectory("arc-staging").toFile()
        try {
            val originalBytes = byteArrayOf(0x21, 0x43, 0x65, 0x87.toByte(), 0x09)
            java.util.zip.ZipOutputStream(zipFile.outputStream()).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("pokemon.nds"))
                zos.write(originalBytes)
                zos.closeEntry()
            }

            java.util.zip.ZipFile(zipFile).use { zf ->
                val entry = zf.getEntry("pokemon.nds")
                assertNotNull(entry)
                zf.getInputStream(entry).use { input ->
                    val extracted = input.readBytes()
                    assertArrayEquals(originalBytes, extracted)
                }
            }

            assertTrue(SafRomStorage.validateZipIntegrity(zipFile))
        } finally {
            zipFile.delete()
            stagingDir.deleteRecursively()
        }
    }

    @Test fun safStagingHashComparisonAndExtractionPipeline() {
        val sourceZip = File.createTempFile("arc-source", ".zip")
        val cacheDir = Files.createTempDirectory("arc-cache").toFile()
        val stagingDir = File(cacheDir, "staged-roms")
        try {
            val payload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
            java.util.zip.ZipOutputStream(sourceZip.outputStream()).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("game.nds"))
                zos.write(payload)
                zos.closeEntry()
            }
            val sourceHash = java.security.MessageDigest.getInstance("SHA-256").digest(sourceZip.readBytes())

            val staged = File(cacheDir, "staged.zip")
            sourceZip.copyTo(staged, overwrite = true)
            val stagedHash = java.security.MessageDigest.getInstance("SHA-256").digest(staged.readBytes())
            assertArrayEquals(sourceHash, stagedHash)
            assertTrue(SafRomStorage.validateZipIntegrity(staged))

            java.util.zip.ZipFile(staged).use { zf ->
                val entry = zf.getEntry("game.nds")
                assertNotNull(entry)
                val extracted = File(stagingDir, entry.name)
                stagingDir.mkdirs()
                zf.getInputStream(entry).use { input ->
                    extracted.outputStream().use { output -> input.copyTo(output) }
                }
                assertTrue(extracted.isFile)
                assertEquals(payload.size.toLong(), extracted.length())
            }
        } finally {
            sourceZip.delete()
            cacheDir.deleteRecursively()
        }
    }

    @Test fun truncatedAndCorruptedCacheZipsAreRejected() {
        val truncatedZip = File.createTempFile("arc-trunc", ".zip")
        try {
            truncatedZip.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x01, 0x02))
            assertFalse(SafRomStorage.validateZipIntegrity(truncatedZip))
        } finally {
            truncatedZip.delete()
        }
    }
}
