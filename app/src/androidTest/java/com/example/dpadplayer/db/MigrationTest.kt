package com.example.dpadplayer.db

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/**
 * Migration tests to ensure DB upgrades from older versions succeed.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java.canonicalName,
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    @Throws(IOException::class)
    fun migrate1To2() {
        // V1 predated schema export; reconstruct its two tables from historical
        // AppDatabase.kt at 3c1eb11334379351e331ed6ce2d23ae58101867e.
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration-test-v1"
        ctx.deleteDatabase(dbName)
        val file = ctx.getDatabasePath(dbName)
        check(file.parentFile?.let { it.exists() || it.mkdirs() } == true)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE playlists (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, createdAt INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE playlist_songs (rowId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, playlistId INTEGER NOT NULL, trackId INTEGER NOT NULL, position INTEGER NOT NULL, FOREIGN KEY(playlistId) REFERENCES playlists(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX index_playlist_songs_playlistId ON playlist_songs(playlistId)")
            db.execSQL("INSERT INTO playlists (id, name, createdAt) VALUES (5, 'Synthetic playlist', 0)")
            db.execSQL("INSERT INTO playlist_songs (rowId, playlistId, trackId, position) VALUES (1, 5, 42, 0)")
            db.version = 1
        }
        val migrated = Room.databaseBuilder(ctx, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4)
            .build()
        try {
            migrated.openHelper.writableDatabase.query(
                "SELECT p.name, s.trackId FROM playlists p JOIN playlist_songs s ON s.playlistId=p.id WHERE p.id=5"
            ).use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("Synthetic playlist", row.getString(0))
                assertEquals(42, row.getInt(1))
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    @Throws(IOException::class)
    fun migrate2To3() {
        val dbName = "migration-test-v2-v3"
        helper.createDatabase(dbName, 2).apply {
            execSQL("INSERT INTO track_cache(trackId, title, sortTitle, artist, sortArtist, albumArtist, sortAlbumArtist, album, sortAlbum, albumId, trackNumber, discNumber, year, genre, duration, dateAdded, albumArtPath) VALUES(42, 'Title', 'Title', 'Artist', 'Artist', 'Artist', 'Artist', 'Album', 'Album', 1, 1, 1, 2024, 'Genre', 123000, 1700000000, '')")
            close()
        }

        val migratedDb = Room.databaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
            dbName
        ).addMigrations(AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4)
            .build()

        try {
            migratedDb.openHelper.writableDatabase.query(
                "SELECT title, sourceUri FROM track_cache WHERE trackId=42"
            ).use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("Title", row.getString(0))
                assertEquals("content://media/external/audio/media/42", row.getString(1))
            }
        } finally {
            migratedDb.close()
        }
    }

    @Test
    @Throws(IOException::class)
    fun migrate3To4() {
        val dbName = "migration-test-v3-v4"
        helper.createDatabase(dbName, 3).apply {
            close()
        }

        val migratedDb = Room.databaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
            dbName
        ).addMigrations(AppDatabase.MIGRATION_3_4)
            .build()

        migratedDb.openHelper.writableDatabase.close()
        migratedDb.close()
    }
}
