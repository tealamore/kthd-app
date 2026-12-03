package com.tealamore.kthd.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(entities = [Task::class, Observation::class, BanditSnapshot::class, PendingRequest::class], version = 8, exportSchema = false)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun taskDao(): TaskDao
    abstract fun observationDao(): ObservationDao
    abstract fun banditSnapshotDao(): BanditSnapshotDao
    abstract fun pendingRequestDao(): PendingRequestDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "task_database"
                )
                // BEFORE RELEASING TO PARTICIPANTS: remove this line and write real migrations.
                // It wipes the whole database on every schema change, including the local copies
                // of the bandits, observations not yet synced and queued requests. Fine while
                // developing; in the study it would silently lose participants' offline data on
                // every app update that touches the schema. See "Before releasing" in TESTING.md.
                .fallbackToDestructiveMigration(true)
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
