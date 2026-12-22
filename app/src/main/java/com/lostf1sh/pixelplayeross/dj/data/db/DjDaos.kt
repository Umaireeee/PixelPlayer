package com.lostf1sh.pixelplayeross.dj.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackAnalysisDao {
    @Query("SELECT * FROM track_analysis")
    fun observeAll(): Flow<List<TrackAnalysisEntity>>

    @Query("SELECT * FROM track_analysis WHERE songId IN (:ids)")
    suspend fun getBySongIds(ids: List<String>): List<TrackAnalysisEntity>

    @Query("SELECT * FROM track_analysis WHERE songId = :id LIMIT 1")
    suspend fun getBySongId(id: String): TrackAnalysisEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TrackAnalysisEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<TrackAnalysisEntity>)

    @Query("DELETE FROM track_analysis WHERE songId NOT IN (:existingIds)")
    suspend fun deleteMissing(existingIds: List<String>)
}

@Dao
interface CustomTransitionDao {
    @Query("SELECT * FROM custom_transitions WHERE fromSongId = :fromId AND toSongId = :toId LIMIT 1")
    suspend fun getTransition(fromId: String, toId: String): CustomTransitionEntity?

    @Query("SELECT * FROM custom_transitions WHERE fromSongId = :fromId")
    fun observeForFromSong(fromId: String): Flow<List<CustomTransitionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CustomTransitionEntity)

    @Query("DELETE FROM custom_transitions WHERE fromSongId = :fromId AND toSongId = :toId")
    suspend fun delete(fromId: String, toId: String)
}

@Dao
interface DiscoveryFeedbackDao {
    @Query("SELECT * FROM discovery_feedback WHERE action = 'KEEP' ORDER BY createdAtMs DESC")
    fun observeWishlist(): Flow<List<DiscoveryFeedbackEntity>>

    @Query("SELECT * FROM discovery_feedback ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun getAllRecent(limit: Int = 200): List<DiscoveryFeedbackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DiscoveryFeedbackEntity)

    @Query("DELETE FROM discovery_feedback WHERE trackKey = :trackKey")
    suspend fun delete(trackKey: String)
}

@Dao
interface DeviceMixProfileDao {
    @Query("SELECT * FROM device_mix_profiles WHERE deviceKey = :deviceKey LIMIT 1")
    suspend fun getByDevice(deviceKey: String): DeviceMixProfileEntity?

    @Query("SELECT * FROM device_mix_profiles")
    fun observeAll(): Flow<List<DeviceMixProfileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DeviceMixProfileEntity)
}

@Dao
interface TrackSemanticDao {
    @Query("SELECT * FROM track_semantic_profiles")
    fun observeAll(): Flow<List<TrackSemanticEntity>>

    @Query("SELECT COUNT(*) FROM track_semantic_profiles WHERE semanticVersion >= :minVersion")
    fun observeFreshCount(minVersion: Int): Flow<Int>

    @Query("SELECT * FROM track_semantic_profiles WHERE songId IN (:ids)")
    suspend fun getBySongIds(ids: List<String>): List<TrackSemanticEntity>

    @Query("SELECT * FROM track_semantic_profiles WHERE songId = :id LIMIT 1")
    suspend fun getBySongId(id: String): TrackSemanticEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TrackSemanticEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<TrackSemanticEntity>)

    @Query("DELETE FROM track_semantic_profiles")
    suspend fun deleteAll()
}
