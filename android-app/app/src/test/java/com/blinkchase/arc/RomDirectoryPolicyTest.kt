package com.blinkchase.arc
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.io.File

class RomDirectoryPolicyTest {
    @Test fun providerPathsAreNeverInvented() {
        assertNull(RomDirectories.primaryTreeCandidate("com.google.android.apps.docs.storage", "primary:Games"))
        assertNull(RomDirectories.primaryTreeCandidate("com.android.externalstorage.documents", "1234-5678:Games"))
        assertNull(RomDirectories.primaryTreeCandidate("com.android.externalstorage.documents", "primary:../secret"))
        assertEquals("/storage/emulated/0/Test Library/DS Games",
            RomDirectories.primaryTreeCandidate("com.android.externalstorage.documents", "primary:Test Library/DS Games"))
    }
    @Test fun rescanningThroughDirectAccessRetainsExistingSafIdentity() {
        val stored = GameFile(id=17,name="Example Game",path="content://provider/game",platform=Platform.DS,isFavorite=true)
        val scanned = GameFile(name="Example Game",path="/storage/emulated/0/Games/Example Game.nds",platform=Platform.DS)
        assertEquals(stored, RomScanner.existingEquivalent(scanned,listOf(stored)))
        assertNull(RomScanner.existingEquivalent(scanned.copy(platform=Platform.GBA),listOf(stored)))
        assertEquals(17,RomScanner.existingEquivalent(scanned,listOf(stored))!!.id)
    }
    @Test fun directPathsMustBeAbsoluteExistingDirectories() {
        val root = Files.createTempDirectory("arc-path-test").toFile()
        try {
            assertEquals(root.canonicalFile, RomDirectories.validateDirect(root.absolutePath))
            listOf("relative/path", File(root, "missing").path).forEach {
                assertTrue(runCatching { RomDirectories.validateDirect(it) }.isFailure)
            }
            val file = File(root, "game.nds").apply { writeText("fixture") }
            assertTrue(runCatching { RomDirectories.validateDirect(file.path) }.isFailure)
        } finally { root.deleteRecursively() }
    }
    @Test fun areSameFileRecognizesDirectAndSafEquivalence() {
        val directPath = "/storage/emulated/0/Test Library/NDS/Example Game.zip"
        val safUri = "content://com.android.externalstorage.documents/document/primary%3ATest%20Library%2FNDS%2FExample%20Game.zip"
        val differentPath = "/storage/emulated/0/Test Library/NDS/Example Game.nds"

        assertTrue(RomScanner.areSameFile(directPath, safUri))
        assertFalse(RomScanner.areSameFile(directPath, differentPath))
    }
    @Test fun reconciliationScoringSelectsBestRecordAndIdentifiesDuplicates() {
        val directGame = GameFile(
            id = 17,
            name = "Example Game",
            path = "/storage/emulated/0/Test Library/NDS/Example Game.zip",
            platform = Platform.DS,
            isFavorite = true,
            coverUrl = "https://example.com/art.png"
        )
        val safGame = GameFile(
            id = 24,
            name = "Example Game",
            path = "content://com.android.externalstorage.documents/document/primary%3ATest%20Library%2FNDS%2FExample%20Game.zip",
            platform = Platform.DS,
            isFavorite = false
        )

        val existingGames = listOf(directGame, safGame)
        val scannedPath = safGame.path

        val sameFileMatches = existingGames.filter { RomScanner.areSameFile(it.path, scannedPath) }
        val equivalentMatches = existingGames.filter { 
            RomScanner.duplicateKey(it.name, it.platform) == RomScanner.duplicateKey("Example Game", Platform.DS)
        }
        val allMatches = (sameFileMatches + equivalentMatches).distinctBy { it.id }
        assertEquals(2, allMatches.size)

        val best = allMatches.minWithOrNull(Comparator { a, b ->
            val aScore = (if (a.isFavorite) 2 else 0) + (if (!a.coverUrl.isNullOrBlank()) 1 else 0)
            val bScore = (if (b.isFavorite) 2 else 0) + (if (!b.coverUrl.isNullOrBlank()) 1 else 0)
            if (aScore != bScore) bScore.compareTo(aScore) else a.id.compareTo(b.id)
        })

        assertNotNull(best)
        assertEquals(17, best!!.id)
        assertTrue(best.isFavorite)
    }
}
