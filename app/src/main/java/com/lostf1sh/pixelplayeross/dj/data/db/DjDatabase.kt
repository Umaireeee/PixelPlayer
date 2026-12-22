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
        DeviceMixProfileEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class DjDatabase : RoomDatabase() {
    abstract fun trackAnalysisDao(): TrackAnalysisDao
    abstract fun customTransitionDao(): CustomTransitionDao
    abstract fun discoveryFeedbackDao(): DiscoveryFeedbackDao
    abstract fun deviceMixProfileDao(): DeviceMixProfileDao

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
    }
}
