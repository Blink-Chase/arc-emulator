package com.blinkchase.arc

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DsZipIdentityTest {
    @Test fun repeatedLaunchesKeepTheCartridgeNameAcrossDirectAndSafArchives() {
        val dir = Files.createTempDirectory("ds-zip").toFile()
        try {
            val title = "Pokemon - White Version (USA, Europe) (NDSi Enhanced)"
            val direct = File(dir, "archive.zip")
            ZipOutputStream(direct.outputStream()).use { zip ->
                listOf("readme.txt", "sub/._hidden.nds", "sub/$title.nds", "second.nds").forEachIndexed { index, name ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(index)
                    zip.closeEntry()
                }
            }
            val staged = direct.copyTo(File(dir, "synthetic-cache-key.zip"))
            val games = listOf(direct, direct, staged).map { GameLoader.extractZipMember(it, dir, "nds") }
            assertEquals(3, games.map { it.parent }.distinct().size)
            for (game in games) {
                assertEquals("$title.nds", game.name)
                assertArrayEquals(byteArrayOf(2), game.readBytes())
                assertEquals(dir, DsCoreStorage.gameSaveDirectory(dir, "desmume_libretro_android.so", game.path))
            }
        } finally { dir.deleteRecursively() }
    }
}
