package com.blinkchase.arc
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ModernDsIntegrationTest {
    @Test fun identitiesAndSavesStayIndependent() {
        val root = File("/fixture/saves")
        val modern = "melondsds_libretro_android.so"
        val legacy = "melonds_libretro_android.so"
        assertTrue(DsCoreStorage.isModern(modern))
        assertFalse(DsCoreStorage.isModern(legacy))
        assertNotEquals(DsCoreStorage.layoutKey(modern), DsCoreStorage.layoutKey(legacy))
        assertEquals(root, DsCoreStorage.saveDirectory(root, legacy))
        assertEquals(File(root, "Pokemon"), DsCoreStorage.stateDirectory(root, "Pokemon", legacy))
        assertNotEquals(DsCoreStorage.stateDirectory(root, "Pokemon", modern), DsCoreStorage.stateDirectory(root, "Pokemon", legacy))
        assertNotEquals(DsCoreStorage.gameSaveDirectory(root, modern, "/one.nds"), DsCoreStorage.gameSaveDirectory(root, modern, "/two.nds"))
        assertEquals(DsCoreStorage.gameSaveDirectory(root, modern, "content://provider/game"), DsCoreStorage.gameSaveDirectory(root, modern, "content://provider/game"))
        assertEquals(2, CoreManager.dsCatalog().map { it.coreId }.toSet().size)
        assertFalse(CoreManager.dsCatalog().first().downloadUrls.containsKey("x86"))
    }
    @Test fun archivesCannotInstallAnotherVariantOrUnsafeEntry() {
        val dir = Files.createTempDirectory("arc-core-package").toFile()
        try {
            val archive = File(dir, "core.zip"); val staged = File(dir, "staged")
            fun zip(vararg names: String) {
                ZipOutputStream(archive.outputStream()).use { out -> names.forEach { out.putNextEntry(ZipEntry(it)); out.write(byteArrayOf(1,2,3)); out.closeEntry() } }
            }
            zip("melonds_libretro_android.so")
            assertTrue(runCatching { CorePackage.extract(archive, CoreManager.MELONDS_DS_CORE_ID, staged) }.isFailure)
            assertFalse(staged.exists())
            zip("../melondsds_libretro_android.so")
            assertTrue(runCatching { CorePackage.extract(archive, CoreManager.MELONDS_DS_CORE_ID, staged) }.isFailure)
            zip("melondsds_libretro_android.so")
            CorePackage.extract(archive, CoreManager.MELONDS_DS_CORE_ID, staged)
            assertArrayEquals(byteArrayOf(1,2,3), staged.readBytes())
            assertTrue(runCatching { CorePackage.validateElf(staged, "arm64-v8a", 4096) }.isFailure)
        } finally { dir.deleteRecursively() }
    }
    @Test fun architectureAndPageAlignmentAreValidatedBeforePublishing() {
        val dir = Files.createTempDirectory("arc-core-elf").toFile()
        try {
            val file = File(dir, "core.so")
            val bytes = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
            bytes.put(byteArrayOf(0x7f,0x45,0x4c,0x46,2,1))
            bytes.putShort(16,3.toShort()); bytes.putShort(18,183.toShort()); bytes.putLong(32,64); bytes.putShort(54,56); bytes.putShort(56,1)
            bytes.putInt(64,1); bytes.putLong(112,4096)
            file.writeBytes(bytes.array())
            assertTrue(CorePackage.validateElf(file,"arm64-v8a",4096).contains("not aligned"))
            assertTrue(runCatching { CorePackage.validateElf(file,"x86_64",4096) }.isFailure)
            assertTrue(runCatching { CorePackage.validateElf(file,"arm64-v8a",16384) }.isFailure)
            bytes.putLong(112,16384); file.writeBytes(bytes.array())
            assertTrue(CorePackage.validateElf(file,"arm64-v8a",16384).contains("aligned"))
        } finally { dir.deleteRecursively() }
    }
}
