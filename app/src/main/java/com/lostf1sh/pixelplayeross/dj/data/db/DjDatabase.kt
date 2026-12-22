package com.lostf1sh.pixelplayeross.dj.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        TrackAnalysisEntity::class,
        CustomTransitionEntity::class,
        DiscoveryFeedbackEntity::class,
        DeviceMixProfileEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class DjDatabase : RoomDatabase() {
    abstract fun trackAnalysisDao(): TrackAnalysisDao
    abstract fun customTransitionDao(): CustomTransitionDao
    abstract fun discoveryFeedbackDao(): DiscoveryFeedbackDao
    abstract fun deviceMixProfileDao(): DeviceMixProfileDao

    companion object {
        const val DB_NAME = "euphoria_dj.db"
    }
}
