package com.autorep.app.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(tableName = "icebreaker_packs")
data class IcebreakerPackEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val title: String,
    val defaultRole: String = "",
    val sortOrder: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "pack_steps",
    foreignKeys = [
        ForeignKey(
            entity = IcebreakerPackEntity::class,
            parentColumns = ["id"],
            childColumns = ["packId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["packId"])]
)
data class PackStepEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val packId: Long,
    val stepType: StepType,
    val textContent: String = "",
    val localFilePath: String = "",
    val displayFileName: String = "",
    val mimeType: String = "",
    val sortOrder: Int = 0
)

data class PackWithSteps(
    @Embedded val pack: IcebreakerPackEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "packId"
    )
    val steps: List<PackStepEntity>
) {
    val sortedSteps: List<PackStepEntity>
        get() = steps.sortedBy { it.sortOrder }
}
