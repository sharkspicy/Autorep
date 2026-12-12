package com.autorep.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class RoomConverters {
    @TypeConverter
    fun fromStepType(type: StepType): String = type.name

    @TypeConverter
    fun toStepType(value: String): StepType =
        runCatching { StepType.valueOf(value) }.getOrDefault(StepType.TEXT)
}

@Database(
    entities = [IcebreakerPackEntity::class, PackStepEntity::class],
    version = 1,
    exportSchema = false
)
@TypeConverters(RoomConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun packDao(): PackDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "autorep_hr.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
