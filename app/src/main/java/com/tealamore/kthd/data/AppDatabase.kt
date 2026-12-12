package com.tealamore.kthd.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(entities = [Task::class, Observation::class, BanditSnapshot::class, PendingRequest::class], version = 8, exportSchema = true)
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
                // Version 8 is the first version released to participants, and its exported
                // schema (app/schemas) is the baseline. From now on every schema change must bump
                // the version and ship a Migration registered with .addMigrations(...), or the app
                // crashes on update instead of losing participants' data. Only development
                // installs from before the pilot (versions 1-7) are still wiped and rebuilt.
                .fallbackToDestructiveMigrationFrom(true, 1, 2, 3, 4, 5, 6, 7)
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
