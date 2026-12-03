package com.tealamore.kthd.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * The bandits last downloaded from `/bandit/sync`, as JSON. There is at most one row. The phone's
 * local bandits are these plus the rewards of observations still pending sync.
 */
@Entity(tableName = "bandit_snapshot")
data class BanditSnapshot(
    @PrimaryKey val id: Int = SINGLE_ROW_ID,
    @ColumnInfo(name = "bandits_json") val banditsJson: String,
    @ColumnInfo(name = "received_at") val receivedAt: Long
) {
    companion object {
        const val SINGLE_ROW_ID = 0
    }
}

@Dao
interface BanditSnapshotDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(snapshot: BanditSnapshot)

    @Query("SELECT * FROM bandit_snapshot WHERE id = 0")
    suspend fun get(): BanditSnapshot?

    @Query("DELETE FROM bandit_snapshot")
    suspend fun deleteAll()
}
