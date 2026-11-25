package com.blinkchase.arc

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.blinkchase.arc.db.GameDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomReconciliationTest {
    private lateinit var db: GameDatabase
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun createDb() {
        db = Room.inMemoryDatabaseBuilder(context, GameDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun closeDb() {
        db.close()
    }

    @Test
    fun directAndSafDuplicatesAreReconciledWithoutConstraintViolation() = runBlocking {
        val gameDao = db.gameDao()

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

        gameDao.insertGames(listOf(directGame, safGame))
        assertEquals(2, gameDao.getGameCount())

        val scannedGame = GameFile(
            name = "Example Game",
            path = "content://com.android.externalstorage.documents/document/primary%3ATest%20Library%2FNDS%2FExample%20Game.zip",
            platform = Platform.DS
        )

        db.withTransaction {
            val currentExisting = gameDao.getAllGamesSnapshot()
            val sameFileMatches = currentExisting.filter { RomScanner.areSameFile(it.path, scannedGame.path) }

            if (sameFileMatches.isNotEmpty()) {
                val best = sameFileMatches.minWithOrNull(Comparator { a, b ->
                    val aScore = (if (a.isFavorite) 2 else 0) + (if (!a.coverUrl.isNullOrBlank()) 1 else 0)
                    val bScore = (if (b.isFavorite) 2 else 0) + (if (!b.coverUrl.isNullOrBlank()) 1 else 0)
                    if (aScore != bScore) bScore.compareTo(aScore) else a.id.compareTo(b.id)
                }) ?: sameFileMatches.first()

                sameFileMatches.filter { it.id != best.id }.forEach { redundant ->
                    gameDao.deleteGame(redundant)
                }

                val updated = best.copy(
                    path = scannedGame.path,
                    name = scannedGame.name,
                    platform = scannedGame.platform
                )
                gameDao.updateGame(updated)
            } else {
                val exactMatch = gameDao.getGameByPath(scannedGame.path)
                if (exactMatch == null) {
                    gameDao.insertGames(listOf(scannedGame))
                }
            }
        }

        val remaining = gameDao.getAllGamesSnapshot()
        assertEquals(1, remaining.size)
        assertEquals(17, remaining[0].id)
        assertTrue(remaining[0].isFavorite)
        assertEquals("https://example.com/art.png", remaining[0].coverUrl)
        assertEquals(scannedGame.path, remaining[0].path)

        // Second and third rescan (Idempotency)
        db.withTransaction {
            val currentExisting = gameDao.getAllGamesSnapshot()
            val sameFileMatches = currentExisting.filter { RomScanner.areSameFile(it.path, scannedGame.path) }
            assertEquals(1, sameFileMatches.size)
        }
        assertEquals(1, gameDao.getGameCount())
    }
}
