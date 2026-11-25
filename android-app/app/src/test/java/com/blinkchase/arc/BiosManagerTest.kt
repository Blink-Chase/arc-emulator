package com.blinkchase.arc

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.nio.file.Files

class BiosManagerTest {
    private fun root() = Files.createTempDirectory("arc-bios-test").toFile()
    private fun req() = BiosManager.BIOS_REGISTRY.first { it.fileName == "bios7.bin" }
    private fun bytes(size: Int = 16384) = ByteArray(size) { (it % 251 + 1).toByte() }
    @Test fun referenceCatalogueMatchesPublishedValues() {
        val expected = mapOf("bios7.bin" to "df692a80a5b1bc90728bc3dfc76cd948", "bios9.bin" to "a392174eb3e572fed6447e956bde4b25",
            "scph5501.bin" to "490f666e1afb15b7362b406ed1cea246", "scph5500.bin" to "8dd7d5296a650fac7319bce665a6a53c",
            "scph5502.bin" to "32736f17079d0b2b7024407c39bd3050", "gba_bios.bin" to "a860e8c0b6d573d191e4ec7db1b1e4f6",
            "saturn_bios.bin" to "af5828fdff51384f99b3c4926be27762")
        for ((name, hash) in expected) assertEquals(hash, BiosManager.BIOS_REGISTRY.first { it.fileName == name }.expectedMd5)
        assertEquals("", BiosManager.BIOS_REGISTRY.first { it.fileName == "firmware.bin" }.expectedMd5)
        assertEquals("", BiosManager.BIOS_REGISTRY.first { it.platform == Platform.PS2 }.expectedMd5)
    }
    @Test fun missingOptionalAndUnusedLegacyFolderDoNotBlockBoot() {
        val root = root()
        try { val system = File(root, "system").apply { mkdirs() }
            assertNull(DsFirmwareValidation.inspect(system))
            File(system, "melonds").mkdirs(); File(system, "melonds/bios7.bin").writeBytes(ByteArray(10))
            assertNull(DsFirmwareValidation.inspect(system))
            assertEquals(BiosManager.BiosStatus.MISSING, BiosManager.scanBiosFiles(root).first().status)
        } finally { root.deleteRecursively() }
    }
    @Test fun mismatchingDigestIsUnverifiedAndZeroOrImpossibleSizesAreInvalid() {
        val root = root()
        try { val file = File(root, "test.bin"); file.writeBytes(bytes())
            assertEquals(BiosManager.BiosStatus.UNVERIFIED, BiosManager.inspect(req(), file).status)
            val fixtureReference = req().copy(expectedMd5 = BiosManager.calculateFileMd5(file))
            assertEquals(BiosManager.BiosStatus.VALID, BiosManager.inspect(fixtureReference, file).status)
            file.writeBytes(ByteArray(16384)); assertEquals(BiosManager.BiosStatus.INVALID, BiosManager.inspect(req(), file, true).status)
            file.writeBytes(bytes(10)); assertEquals(BiosManager.BiosStatus.INVALID, BiosManager.inspect(req(), file).status)
            assertTrue(file.exists())
        } finally { root.deleteRecursively() }
    }
    @Test fun firmwareVariantsNeverRequireUniversalMd5() {
        val root = root()
        try { val req = BiosManager.BIOS_REGISTRY.first { it.fileName == "firmware.bin" }; val file = File(root, "firmware.bin")
            for (size in listOf(131072, 262144, 524288)) { file.writeBytes(bytes(size)); assertEquals(BiosManager.BiosStatus.UNVERIFIED, BiosManager.inspect(req, file, true).status) }
        } finally { root.deleteRecursively() }
    }
    @Test fun scansIgnoreHugeUnrelatedTreesAndReuseHashesUntilMetadataChanges() {
        val root = root()
        try { val system = File(root, "system").apply { mkdirs() }; val file = File(system, "bios7.bin"); file.writeBytes(bytes())
            val other = File(system, "unrelated").apply { mkdirs() }
            repeat(500) { File(other, "file-$it.bin").writeBytes(bytes(32)) }
            java.io.RandomAccessFile(File(other, "huge.bin"), "rw").use { it.setLength(1024L * 1024 * 1024) }
            BiosManager.invalidate(); val before = BiosManager.hashReads
            BiosManager.scanBiosFiles(root); assertEquals(before + 1, BiosManager.hashReads)
            BiosManager.scanBiosFiles(root); assertEquals(before + 1, BiosManager.hashReads)
            file.setLastModified(file.lastModified() + 3000); BiosManager.scanBiosFiles(root); assertEquals(before + 2, BiosManager.hashReads)
            BiosManager.scanBiosFiles(root, true); assertEquals(before + 3, BiosManager.hashReads)
        } finally { root.deleteRecursively() }
    }
    @Test fun stagingFailuresAndCancellationPreserveInstalledData() {
        val root = root()
        try { val file = File(root, "system/bios7.bin").apply { parentFile!!.mkdirs(); writeBytes(bytes()) }; val original = file.readBytes()
            val stageDir = File(root, "private")
            assertThrows(IllegalArgumentException::class.java) { BiosManager.stage(stageDir, req(), ByteArray(16384).inputStream()) }
            val broken = object : InputStream() { override fun read(): Int = throw java.io.IOException("fixture") }
            assertThrows(java.io.IOException::class.java) { BiosManager.stage(stageDir, req(), broken) }
            val staged = BiosManager.stage(stageDir, req(), bytes().inputStream()); staged.file.delete() // UI Cancel
            assertArrayEquals(original, file.readBytes()); assertTrue(stageDir.listFiles()!!.isEmpty())
        } finally { root.deleteRecursively() }
    }
    @Test fun publishRejectsConcurrentReplacementAndModifiedStaging() {
        val root = root()
        try { val system = File(root, "system").apply { mkdirs() }; val target = File(system, "bios7.bin")
            val staged = BiosManager.stage(File(root, "private"), req(), bytes().inputStream())
            target.writeBytes(bytes())
            assertThrows(IllegalStateException::class.java) { BiosManager.publish(root, staged, "missing") }
            val identity = BiosManager.fingerprint(target); staged.file.writeBytes(ByteArray(16384))
            assertThrows(IllegalStateException::class.java) { BiosManager.publish(root, staged, identity) }
            assertArrayEquals(bytes(), target.readBytes())
        } finally { root.deleteRecursively() }
    }
    @Test fun atomicInstallAndExplicitBackupRemovalDoNotTouchSavesOrOtherBios() {
        val root = root()
        try { val system = File(root, "system").apply { mkdirs() }; val other = File(system, "gba_bios.bin").apply { writeText("untouched") }
            val save = File(root, "saves/game.sav").apply { parentFile!!.mkdirs(); writeText("save") }
            val staged = BiosManager.stage(File(root, "private"), req(), bytes().inputStream())
            val target = BiosManager.publish(root, staged, "missing"); assertArrayEquals(bytes(), target.readBytes()); assertFalse(staged.file.exists())
            val backup = BiosManager.backup(root, target, true, BiosManager.fingerprint(target)); assertFalse(target.exists()); assertArrayEquals(bytes(), backup.readBytes())
            assertEquals("untouched", other.readText()); assertEquals("save", save.readText())
        } finally { root.deleteRecursively() }
    }
    @Test fun pathsCannotEscapeSystemDirectory() {
        val root = root()
        try { val staged = BiosManager.stage(File(root, "private"), req().copy(relativePath = "../saves/danger"), bytes().inputStream())
            assertThrows(IllegalArgumentException::class.java) { BiosManager.publish(root, staged, "missing") }
        } finally { root.deleteRecursively() }
    }
    @Test fun ps2AndDsImportsTargetActualCoreLookupPaths() {
        assertEquals("pcsx2/bios/scph39001.bin", BiosManager.BIOS_REGISTRY.first { it.platform == Platform.PS2 }.relativePath)
        assertTrue(BiosManager.BIOS_REGISTRY.filter { it.platform == Platform.DS }.all { it.relativePath == it.fileName && it.isOptional })
    }
}
