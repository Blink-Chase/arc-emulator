package com.blinkchase.arc

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalRomMetadataTest {
    @get:Rule val temporary = TemporaryFolder()
    private val nfo = """
        Filename: l\LASTNINJ_09747_01.zip
        Unique-ID: 9747
        Name: Last Ninja, The
        Published: 1986 Ahoy!/Ion International, Inc.
        Coding: Cleveland M. Blakemore
        Language: English
        Genre: Arcade - Platformer
        PAL/NTSC: PAL(+NTSC?)
        Command: https://example.invalid
    """.trimIndent()

    private fun zip(file: File, vararg members: Pair<String, ByteArray>): File = file.apply {
        ZipOutputStream(outputStream()).use { out ->
            for ((name, data) in members) {
                out.putNextEntry(ZipEntry(name)); out.write(data); out.closeEntry()
            }
        }
    }

    @Test fun c64CartridgeEvidenceOverridesAmigaFolderAndPreservesRowIdentity() {
        val folder = temporary.newFolder("Amiga")
        val cartridge = File(folder, "Bubble Burst (USA, Europe).crt").apply { writeText("C64 CARTRIDGE   ") }
        assertEquals(Platform.C64, detectConsolePlatform(cartridge))
        val scanned = RomScanner.scan(folder).single()
        val before = scanned.copy(id = 42, platform = Platform.AMIGA, isFavorite = true, lastPlayed = 12,
            coverUrl = "/local/manual.png", artworkProvider = "LOCAL")
        assertEquals(before.copy(platform = Platform.C64), before.reconcileScannedGame(scanned))
        assertEquals(before, before.reconcileScannedGame(scanned.copy()))
        assertEquals(Platform.C64, detectConsolePlatform(cartridge.name, "/Amiga/${cartridge.name}", cartridge.length(),
            open = { cartridge.inputStream() }))
    }

    @Test fun gameBaseNfoRequiresMatchingArchiveAndPlatformEvidence() {
        assertTrue(parseLocalGameInfo(nfo.toByteArray())!!.isAhoyNinja)
        assertEquals("The Last Ninja", parseLocalGameInfo(nfo.toByteArray())?.title)
        assertFalse(parseLocalGameInfo(nfo.replace("1986", "1987").replace("Ahoy!", "System 3").toByteArray())!!.isAhoyNinja)
        assertNull(parseLocalGameInfo(nfo.toByteArray() + ByteArray(17000)))
        val original = zip(temporary.newFile("LASTNINJ_09747_01.zip"), "VERSION.NFO" to nfo.toByteArray(),
            "LASTNINJ.T64" to "C64 tape image file".toByteArray())
        for (file in listOf(original, null)) {
            val metadata = localRomMetadata(original.name, original.length(), file, open = { original.inputStream() })
            assertEquals(Platform.C64, metadata.platform)
            assertTrue(metadata.info!!.isAhoyNinja)
        }
        val other = zip(temporary.newFile("Other.zip"), "VERSION.NFO" to nfo.toByteArray(),
            "OTHER.T64" to "C64 tape image file".toByteArray())
        assertNull(localRomMetadata(other.name, other.length(), other).info)
        val mixed = zip(temporary.newFile("Mixed.zip"), "ONE.T64" to "C64 tape image file".toByteArray(),
            "TWO.ADF" to "DOS".toByteArray())
        assertTrue(localRomMetadata(mixed.name, mixed.length(), mixed).ambiguous)
        val large = zip(temporary.newFile("Large.zip"), "large.txt" to ByteArray(2200000),
            "ONE.T64" to "C64 tape image file".toByteArray())
        assertNull(localRomMetadata(large.name, large.length(), open = { large.inputStream() }).platform)
    }

    @Test fun n64ArchivePrefersCartridgeRegionAndRevisionToOuterDisplayName() {
        val header = ByteArray(64)
        byteArrayOf(0x80.toByte(), 0x37, 0x12, 0x40).copyInto(header)
        header[62] = 'P'.code.toByte()
        header[63] = 1
        val file = zip(temporary.newFile("Banjo-Kazooie.zip"), "Banjo-Kazooie (Europe) (Rev 1).z64" to header)
        val found = localRomMetadata(file.name, file.length(), file)
        assertEquals(N64ArtworkHeader("eu", "rev1"), found.n64)
        assertEquals("Banjo-Kazooie (Europe) (Rev 1).z64", found.memberName)
    }
}
