package com.devsstream.pos.data.server

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.devsstream.pos.domain.server.SaveResult
import com.devsstream.pos.domain.server.ServerOrderRecord
import com.devsstream.pos.domain.server.ServerOrderStore

@Entity(tableName = "server_orders", indices = [Index(value = ["clientOrderId"], unique = true)])
data class ServerOrderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val clientOrderId: String,
    val payloadJson: String,
    val receivedAtServerMs: Long,
)

@Dao
interface ServerOrderDao {
    @Query("SELECT * FROM server_orders WHERE clientOrderId = :clientOrderId")
    suspend fun byClient(clientOrderId: String): ServerOrderEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(e: ServerOrderEntity): Long

    @Query("SELECT * FROM server_orders ORDER BY id")
    suspend fun all(): List<ServerOrderEntity>

    @Query("SELECT COUNT(*) FROM server_orders")
    suspend fun count(): Int
}

@Database(entities = [ServerOrderEntity::class], version = 1, exportSchema = true)
abstract class ServerDatabase : RoomDatabase() {
    abstract fun orders(): ServerOrderDao
}

class RoomServerOrderStore(private val db: ServerDatabase) : ServerOrderStore {
    private val dao = db.orders()

    override suspend fun saveIfAbsent(clientOrderId: String, payloadJson: String, receivedAtServerMs: Long): SaveResult =
        db.withTransaction {
            dao.byClient(clientOrderId)?.let { return@withTransaction SaveResult(it.toRecord(), created = false) }
            val id = dao.insert(ServerOrderEntity(clientOrderId = clientOrderId, payloadJson = payloadJson, receivedAtServerMs = receivedAtServerMs))
            val saved = dao.byClient(clientOrderId) ?: error("server order vanished")
            SaveResult(saved.toRecord(), created = id != -1L)
        }

    override suspend fun all(): List<ServerOrderRecord> = dao.all().map { it.toRecord() }
    override suspend fun count(): Int = dao.count()

    private fun ServerOrderEntity.toRecord() = ServerOrderRecord(
        serverOrderNo = "SRV-" + id.toString().padStart(6, '0'),
        clientOrderId = clientOrderId,
        payloadJson = payloadJson,
        receivedAtServerMs = receivedAtServerMs,
    )
}
