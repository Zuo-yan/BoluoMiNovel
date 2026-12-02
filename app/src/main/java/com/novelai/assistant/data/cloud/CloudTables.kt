package com.novelai.assistant.data.cloud

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(tableName = "cloud_replica")
data class CloudReplicaRow(
    @PrimaryKey val key: String,
    val revision: Long,
    val stamp: Long,
    val cloudValue: String?,
    val localValue: String?
)

@Entity(tableName = "cloud_queue")
data class CloudQueueRow(
    @PrimaryKey val key: String,
    val operation: String,
    val base: Long,
    val stamp: Long,
    val value: String?
)

@Entity(tableName = "cloud_book_identity")
data class CloudBookIdentityRow(@PrimaryKey val localId: String, val syncId: String)

@Entity(tableName = "cloud_state")
data class CloudStateRow(@PrimaryKey val name: String, val value: Long)

@Dao
interface CloudDao {
    @Query("SELECT * FROM cloud_replica")
    suspend fun replica(): List<CloudReplicaRow>

    @Query("SELECT * FROM cloud_replica WHERE `key` = :key")
    suspend fun replica(key: String): CloudReplicaRow?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveReplica(row: CloudReplicaRow)

    @Query("SELECT * FROM cloud_queue ORDER BY `key`")
    suspend fun queued(): List<CloudQueueRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueue(row: CloudQueueRow)

    @Query("DELETE FROM cloud_queue WHERE operation = :operation")
    suspend fun acknowledge(operation: String)

    @Query("SELECT * FROM cloud_book_identity")
    suspend fun identities(): List<CloudBookIdentityRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun identify(row: CloudBookIdentityRow)

    @Query("SELECT value FROM cloud_state WHERE name = :name")
    suspend fun value(name: String): Long?

    @Query("SELECT EXISTS(SELECT 1 FROM cloud_state WHERE name NOT IN (:excludedStates)) OR EXISTS(SELECT 1 FROM cloud_replica) OR EXISTS(SELECT 1 FROM cloud_queue)")
    suspend fun hasSyncHistory(excludedStates: List<String>): Boolean

    @Query("DELETE FROM cloud_state WHERE name = :name")
    suspend fun removeState(name: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun set(row: CloudStateRow)
}

internal val CLOUD_MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS cloud_replica (`key` TEXT NOT NULL PRIMARY KEY, revision INTEGER NOT NULL, stamp INTEGER NOT NULL, cloudValue TEXT, localValue TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS cloud_queue (`key` TEXT NOT NULL PRIMARY KEY, operation TEXT NOT NULL, base INTEGER NOT NULL, stamp INTEGER NOT NULL, value TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS cloud_book_identity (localId TEXT NOT NULL PRIMARY KEY, syncId TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS cloud_state (name TEXT NOT NULL PRIMARY KEY, value INTEGER NOT NULL)")
    }
}
