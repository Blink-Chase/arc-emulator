package com.blinkchase.arc

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArtworkPlatformReliabilityTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun header(offset: Int, text: String, bytes: Int = 2048): ByteArray =
        ByteArray(bytes).apply { text.toByteArray().copyInto(this, offset) }

    @Test fun distinguishesSegaDiscAndCartridgeHeaders() {
        assertEquals(SegaMedia.SATURN, segaHeader(header(16, "SEGA SEGASATURN")))
        assertEquals(SegaMedia.DREAMCAST, segaHeader(header(24, "SEGA SEGAKATANA")))
        assertEquals(SegaMedia.SEGA_CD, segaHeader(header(0, "SEGADISCSYSTEM")))
        assertEquals(SegaMedia.GENESIS, segaHeader(header(0x100, "SEGA GENESIS")))
        assertEquals(SegaMedia.SEGA_32X, segaHeader(header(0x100, "SEGA GENESIS 32X")))
        assertNull(segaHeader(header(0x100, "SEGA")))
    }

    @Test fun sharedSegaFolderDoesNotWinOverCueDataTrack() {
        val dir = temporary.newFolder("Sega")
        val cue = File(dir, "Sega Rally Championship.cue").apply {
            writeText("FILE \"disc.bin\" BINARY\n TRACK 01 MODE2/2352\n INDEX 01 00:02:00\n TRACK 02 AUDIO\n INDEX 01 01:00:00")
        }
        val raw = header(150 * 2352 + 24, "SEGA SEGASATURN", 152 * 2352)
        File(dir, "disc.bin").writeBytes(raw)
        assertEquals(Platform.SATURN, detectConsolePlatform(cue))
        assertEquals(Platform.SATURN, detectConsolePlatform(cue.name, "primary:ROMs/Sega/${cue.name}", 0,
            open = { cue.readBytes().inputStream() }, openSibling = { raw.inputStream() }))
        assertEquals(Platform.SATURN, RomScanner.scan(dir).single().platform)
        assertEquals(Platform.SATURN, detectConsolePlatform("Renamed.iso", "/Sega/Genesis/Renamed.iso", 2048,
            open = { header(0, "SEGA SEGASATURN").inputStream() }))
    }

    @Test fun chdUsesContainerAndDiscIdentityAndNeverScansCompressedBytesForSega() {
        fun chd(magic: Boolean) = ByteBuffer.allocate(1024).apply {
            put(if (magic) "MComprHD".toByteArray() else ByteArray(8))
            putInt(124)
            putInt(5)
            position(256)
            put("SEGA SEGASATURN".toByteArray())
        }.array()
        fun detect(name: String, path: String, magic: Boolean = true) =
            detectConsolePlatform(name, path, 24_000, open = { chd(magic).inputStream() })
        assertEquals(Platform.SATURN, detect("Sega Touring Car Championship (USA).chd",
            "/ROMs/Sega/Sega Touring Car Championship (USA).chd"))
        assertEquals(Platform.SATURN, detect("Renamed.chd", "/ROMs/Sega Saturn/Renamed.chd"))
        assertEquals(Platform.UNKNOWN, detect("Renamed.chd", "/ROMs/Sega/Renamed.chd"))
        assertEquals(Platform.UNKNOWN, detect("Sega Touring Car Championship.chd",
            "/ROMs/Sega/Sega Touring Car Championship.chd", false))
    }

    @Test fun zippedSaturnDiscUsesLocalAndStreamingEvidence() {
        val zip = temporary.newFile("Saturn fixture.zip")
        ZipOutputStream(zip.outputStream()).use {
            it.putNextEntry(ZipEntry("disc.iso"))
            it.write(header(0, "SEGA SEGASATURN"))
            it.closeEntry()
        }
        assertEquals(Platform.SATURN, detectConsolePlatform(zip))
        assertEquals(Platform.SATURN, detectConsolePlatform("fixture.zip", "/ROMs/Sega/fixture.zip", zip.length(),
            open = { zip.inputStream() }))
    }

    @Test fun reconciliationKeepsIdentityAndManualCoverAndMovesCoreFamily() {
        val game = GameFile(id = 17, name = "Sega Rally Championship", path = "/Sega/Rally.cue", platform = Platform.GENESIS,
            lastPlayed = 412, isFavorite = true, coverUrl = "/manual/cover.png", artworkProvider = ArtworkProvider.LOCAL.name)
        val corrected = game.reconcileScannedGame(game.copy(path = "content://alias", platform = Platform.SATURN))
        assertEquals(game.copy(platform = Platform.SATURN), corrected)
        val automatic = game.copy(artworkProvider = ArtworkProvider.GITHUB.name, artworkType = "Named_Snaps")
            .reconcileScannedGame(corrected)
        assertEquals(obsoleteArtworkProvider, automatic.artworkProvider)
        assertEquals("previous platform", automatic.coverIssue())
    }

    @Test fun coverPolicyRejectsAutomaticNonCoversAndWrongPlatformButKeepsManualArtwork() {
        val game = GameFile(id = 17, name = "Gran Turismo 4", path = "/GT4.chd", platform = Platform.PS2,
            coverUrl = "/artwork/stored.png", artworkProvider = ArtworkProvider.GITHUB.name, artworkType = "Named_Titles")
        assertNotNull(game.coverIssue())
        assertNull(game.copy(artworkProvider = ArtworkProvider.LOCAL.name).coverIssue())
        val ps2 = "https://raw.githubusercontent.com/libretro-thumbnails/Sony_-_PlayStation_2/master/Named_Boxarts/"
        val legacy = game.copy(artworkType = null, artworkSourceUrl = null, artworkProvider = null,
            coverUrl = ps2 + "Gran%20Turismo%204%20(USA,%20Canada)%20(v1.01).png")
        assertNull(legacy.coverIssue())
        assertNotNull(legacy.copy(coverUrl = legacy.coverUrl?.replace("Named_Boxarts", "Named_Snaps")).coverIssue())
        assertNotNull(legacy.copy(coverUrl = legacy.coverUrl?.replace("Sony_-_PlayStation_2", "Sony_-_PlayStation")).coverIssue())
        assertNotNull(legacy.copy(coverUrl = ps2 + "Gran%20Turismo%204%20Prologue%20(Japan).png").coverIssue())
    }

    @Test fun whdloadAliasesKeepAfterBurnerReleasesSeparate() {
        val fixture = GameFile(name = "AfterBurner88_v1.0", path = "/Amiga/AfterBurner88.lha", platform = Platform.AMIGA)
        assertEquals(1988, amigaArtworkRelease(fixture)?.year)
        assertEquals("Activision", amigaArtworkRelease(fixture)?.publisher)
        assertEquals(listOf("After Burner", "Afterburner"), artworkNames(fixture))
        val sequel = fixture.copy(name = "AfterBurner89", path = "/Amiga/AfterBurner89.lha")
        assertEquals(1989, amigaArtworkRelease(sequel)?.year)
        assertFalse(artworkNames(sequel).any { it in artworkNames(fixture) })
        assertTrue(amigaBases("AlienBreed2_v1.2_AGA_2MB").any { it.contains("2") && it.contains("AGA") })
        assertNull(amigaArtworkRelease(fixture.copy(name = "After Burner 2", path = "/Amiga/After Burner 2.lha")))
    }

    @Test fun equivalentCatalogueReleaseKeepsBoundedAlternativesAndRejectsDifferentRegions() {
        val covers = listOf("A Game (USA) (En)", "A Game (USA) (En,Fr)", "A Game (Japan) (Ja)")
        val index = ArtworkIndex(covers.map { ArtworkEntry(it, it) })
        assertEquals(covers.take(2).toSet(), index.match(listOf("A Game (USA)"), equivalentReleases = true).choices.toSet())
        assertTrue(index.match(listOf("A Game"), equivalentReleases = true).ambiguous)
    }

    @Test fun lynxLegacyNamesIncludeVerifiedBoxArtWhenTheCatalogueIsUnavailable() {
        val battlezone = GameFile(name = "Battlezone 2000 (1996)", path = "/Lynx/Battlezone.lnx", platform = Platform.LYNX)
        val pinball = battlezone.copy(name = "Pinball Jam (1992)")
        assertEquals("Battlezone 2000 (USA, Europe)", directArtworkNames(artworkNames(battlezone)).first())
        assertEquals("Pinball Jam (USA, Europe)", directArtworkNames(artworkNames(pinball)).first())
        assertFalse(artworkNames(battlezone.copy(name = "Battlezone 2000 (Prototype) (1996)"))
            .contains("Battlezone 2000 (USA, Europe)"))
    }

    @Test fun artworkLogsFilterRoutineFrameworkLinesButKeepFailures() {
        assertTrue(DiagnosticPolicy.isRoutineFrameworkLog("D", "InputTransport", "Input channel destroyed: token"))
        assertTrue(DiagnosticPolicy.isRoutineFrameworkLog("I", "WindowOnBackDispatcher", "setTopOnBackInvokedCallback callback"))
        assertTrue(DiagnosticPolicy.isRoutineFrameworkLog("I", "View", "setRequestedFrameRate frameRate=NaN"))
        assertFalse(DiagnosticPolicy.isRoutineFrameworkLog("W", "View", "setRequestedFrameRate frameRate=NaN"))
        assertFalse(DiagnosticPolicy.isRoutineFrameworkLog("I", "ArcNative", "setRequestedFrameRate frameRate=NaN"))
        assertEquals("Game", artworkLogName("C:\\Users\\Private\\Game"))
    }
}
