package com.lostf1sh.pixelplayeross.dj.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TrackAnalysisEntity::class,
        CustomTransitionEntity::class,
        DiscoveryFeedbackEntity::class,
        DeviceMixProfileEntity::class,
        TrackSemanticEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class DjDatabase : RoomDatabase() {
    abstract fun trackAnalysisDao(): TrackAnalysisDao
    abstract fun customTransitionDao(): CustomTransitionDao
    abstract fun discoveryFeedbackDao(): DiscoveryFeedbackDao
    abstract fun deviceMixProfileDao(): DeviceMixProfileDao
    abstract fun trackSemanticDao(): TrackSemanticDao

    companion object {
        const val DB_NAME = "euphoria_dj.db"

        /** Non-destructive 1 -> 2 upgrade: adds vibe features with safe legacy defaults. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE track_analysis ADD COLUMN brightness REAL NOT NULL DEFAULT -1.0"
                )
                db.execSQL(
                    "ALTER TABLE track_analysis ADD COLUMN punch REAL NOT NULL DEFAULT -1.0"
                )
                db.execSQL(
                    "ALTER TABLE track_analysis ADD COLUMN analysisVersion INTEGER NOT NULL DEFAULT 1"
                )
            }
        }

        /** Non-destructive 2 -> 3 upgrade: adds cached AI semantic profiles table. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `track_semantic_profiles` (
                        `songId` TEXT NOT NULL,
                        `metadataHash` TEXT NOT NULL,
                        `cleanTitle` TEXT NOT NULL,
                        `cleanArtist` TEXT NOT NULL,
                        `language` TEXT NOT NULL,
                        `genre` TEXT NOT NULL,
                        `subgenre` TEXT NOT NULL,
                        `moodTagsCsv` TEXT NOT NULL,
                        `isMusicTrack` INTEGER NOT NULL DEFAULT 1,
                        `lateNightScore` REAL NOT NULL DEFAULT 0.5,
                        `focusScore` REAL NOT NULL DEFAULT 0.5,
                        `grooveScore` REAL NOT NULL DEFAULT 0.5,
                        `peakScore` REAL NOT NULL DEFAULT 0.5,
                        `semanticVersion` INTEGER NOT NULL DEFAULT 1,
                        `enrichedAtMs` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`songId`)
                    )
                    """.trimIndent()
                )
            }
        }

        /** Non-destructive 3 -> 4 upgrade: adds real 3-zone intro/outro silence & beat-phase columns. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE track_analysis ADD COLUMN audioStartMs INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE track_analysis ADD COLUMN audioEndMs INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE track_analysis ADD COLUMN introBeatPhaseMs INTEGER NOT NULL DEFAULT -1"
                )
                db.execSQL(
                    "ALTER TABLE track_analysis ADD COLUMN outroBeatPhaseMs INTEGER NOT NULL DEFAULT -1"
                )
            }
        }
    }
}
