package com.autorep.app.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface PackDao {

    @Transaction
    @Query("SELECT * FROM icebreaker_packs ORDER BY sortOrder ASC, updatedAt DESC")
    fun observeAllPacksWithSteps(): Flow<List<PackWithSteps>>

    @Transaction
    @Query("SELECT * FROM icebreaker_packs ORDER BY sortOrder ASC, updatedAt DESC")
    suspend fun getAllPacksWithSteps(): List<PackWithSteps>

    @Transaction
    @Query("SELECT * FROM icebreaker_packs WHERE id = :packId LIMIT 1")
    suspend fun getPackWithStepsById(packId: Long): PackWithSteps?

    @Query("SELECT COUNT(*) FROM icebreaker_packs")
    suspend fun getPackCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPack(pack: IcebreakerPackEntity): Long

    @Update
    suspend fun updatePack(pack: IcebreakerPackEntity)

    @Delete
    suspend fun deletePack(pack: IcebreakerPackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStep(step: PackStepEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSteps(steps: List<PackStepEntity>)

    @Update
    suspend fun updateStep(step: PackStepEntity)

    @Delete
    suspend fun deleteStep(step: PackStepEntity)

    @Query("DELETE FROM pack_steps WHERE packId = :packId")
    suspend fun deleteStepsByPackId(packId: Long)
}
