package com.blinkchase.arc.db

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.blinkchase.arc.GameFile
import com.blinkchase.arc.Platform
import com.blinkchase.arc.ControllerProfile
import com.blinkchase.arc.ControllerModel
import kotlinx.coroutines.flow.Flow

@Dao
interface GameDao {
    @Query("SELECT * FROM games ORDER BY name ASC")
    fun getAllGames(): Flow<List<GameFile>>

    @Query("SELECT * FROM games ORDER BY name ASC")
    suspend fun getAllGamesSnapshot(): List<GameFile>

    @Query("SELECT * FROM games WHERE platform = :platform ORDER BY name ASC")
    fun getGamesByPlatform(platform: Platform): Flow<List<GameFile>>

    @Query("SELECT * FROM games WHERE path = :path LIMIT 1")
    suspend fun getGameByPath(path: String): GameFile?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGames(games: List<GameFile>)

    @Update
    suspend fun updateGame(game: GameFile)

    @Query("UPDATE games SET isFavorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: Int, favorite: Boolean)

    @Query("UPDATE games SET lastPlayed = :played WHERE id = :id")
    suspend fun setLastPlayed(id: Int, played: Long)

    @Query("UPDATE games SET lastPlayed = CASE WHEN :played > 0 THEN :played ELSE lastPlayed END, isFavorite = isFavorite OR :favorite WHERE id = :id")
    suspend fun mergeImportedGameHistory(id: Int, played: Long, favorite: Boolean)

    @Query("""
        UPDATE games SET coverUrl = :cover, artworkProvider = :provider,
        artworkSourceUrl = :source, artworkType = :type
        WHERE id = :id AND path = :path AND platform = :platform AND coverUrl IS :previous
            AND artworkProvider IS :previousProvider
    """)
    suspend fun replaceArtwork(id: Int, path: String, platform: Platform, previous: String?, previousProvider: String?,
        cover: String, provider: String,
        source: String?, type: String?): Int

    @Query("SELECT COUNT(*) FROM games")
    suspend fun getGameCount(): Int

    @Delete
    suspend fun deleteGame(game: GameFile)

    @Query("DELETE FROM games")
    suspend fun deleteAll()
}

@Dao
interface InputDao {
    @Query("SELECT * FROM controller_profiles WHERE deviceName = :name AND platform = :platform AND gamePath = :gamePath LIMIT 1")
    suspend fun getProfile(name: String, platform: String = "", gamePath: String = ""): ControllerProfile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveProfile(profile: ControllerProfile)

    @Query("SELECT * FROM controller_profiles")
    fun getAllProfiles(): Flow<List<ControllerProfile>>
}

class Converters {
    @TypeConverter
    fun fromPlatform(value: Platform): String = value.name

    @TypeConverter
    fun toPlatform(value: String): Platform = try {
        Platform.valueOf(value)
    } catch (e: Exception) {
        Platform.UNKNOWN
    }

    @TypeConverter
    fun fromControllerModel(value: ControllerModel): String = value.name

    @TypeConverter
    fun toControllerModel(value: String): ControllerModel = try {
        if (value == "NINTENDO") ControllerModel.N64 else ControllerModel.valueOf(value)
    } catch (e: Exception) {
        ControllerModel.GENERIC_ABXY
    }

    @TypeConverter
    fun fromIntMap(map: Map<Int, Int>): String {
        return map.entries.joinToString(";") { "${it.key}:${it.value}" }
    }

    @TypeConverter
    fun toIntMap(value: String): Map<Int, Int> {
        if (value.isBlank()) return emptyMap()
        return try {
            value.split(";").associate {
                val (k, v) = it.split(":")
                k.toInt() to v.toInt()
            }
        } catch (e: Exception) {
            emptyMap()
        }
    }
}

@Database(entities = [GameFile::class, ControllerProfile::class], version = 7, exportSchema = false)
@TypeConverters(Converters::class)
abstract class GameDatabase : RoomDatabase() {
    abstract fun gameDao(): GameDao
    abstract fun inputDao(): InputDao

    companion object {
        internal val migration1To5 = object : Migration(1, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS controller_profiles (
                        deviceName TEXT NOT NULL, platform TEXT NOT NULL, gamePath TEXT NOT NULL,
                        buttonMap TEXT NOT NULL, axisMap TEXT NOT NULL,
                        PRIMARY KEY(deviceName, platform, gamePath)
                    )
                """.trimIndent())
            }
        }
        internal val migration5To6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (column in listOf("coverUrl", "thumbnailUrl", "description")) {
                    db.execSQL("ALTER TABLE games ADD COLUMN $column TEXT")
                }
                db.execSQL("ALTER TABLE controller_profiles ADD COLUMN model TEXT NOT NULL DEFAULT 'GENERIC_ABXY'")
            }
        }
        internal val migration6To7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (column in listOf("artworkProvider", "artworkSourceUrl", "artworkType")) {
                    db.execSQL("ALTER TABLE games ADD COLUMN $column TEXT")
                }
            }
        }

        @Volatile
        private var INSTANCE: GameDatabase? = null

        fun getDatabase(context: Context): GameDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE?.let { return@synchronized it }
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    GameDatabase::class.java,
                    "arc_database"
                )
                .addMigrations(migration1To5, migration5To6, migration6To7)
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
