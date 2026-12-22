package com.lostf1sh.pixelplayeross.dj.di

import android.content.Context
import androidx.room.Room
import com.lostf1sh.pixelplayeross.dj.data.db.CustomTransitionDao
import com.lostf1sh.pixelplayeross.dj.data.db.DeviceMixProfileDao
import com.lostf1sh.pixelplayeross.dj.data.db.DiscoveryFeedbackDao
import com.lostf1sh.pixelplayeross.dj.data.db.DjDatabase
import com.lostf1sh.pixelplayeross.dj.data.db.TrackAnalysisDao
import com.lostf1sh.pixelplayeross.dj.data.db.TrackSemanticDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DjModule {

    @Singleton
    @Provides
    fun provideDjDatabase(@ApplicationContext context: Context): DjDatabase {
        return Room.databaseBuilder(
            context.applicationContext,
            DjDatabase::class.java,
            DjDatabase.DB_NAME
        )
            .addMigrations(
                DjDatabase.MIGRATION_1_2,
                DjDatabase.MIGRATION_2_3,
                DjDatabase.MIGRATION_3_4
            )
            .build()
    }

    @Singleton
    @Provides
    fun provideTrackAnalysisDao(database: DjDatabase): TrackAnalysisDao {
        return database.trackAnalysisDao()
    }

    @Singleton
    @Provides
    fun provideCustomTransitionDao(database: DjDatabase): CustomTransitionDao {
        return database.customTransitionDao()
    }

    @Singleton
    @Provides
    fun provideDiscoveryFeedbackDao(database: DjDatabase): DiscoveryFeedbackDao {
        return database.discoveryFeedbackDao()
    }

    @Singleton
    @Provides
    fun provideDeviceMixProfileDao(database: DjDatabase): DeviceMixProfileDao {
        return database.deviceMixProfileDao()
    }

    @Singleton
    @Provides
    fun provideTrackSemanticDao(database: DjDatabase): TrackSemanticDao {
        return database.trackSemanticDao()
    }
}
