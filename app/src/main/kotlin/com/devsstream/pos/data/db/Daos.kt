package com.devsstream.pos.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CheckoutDao {
    @Query("SELECT * FROM checkouts WHERE status = 'OPEN' ORDER BY id LIMIT 1")
    suspend fun open(): CheckoutEntity?

    @Query("SELECT * FROM checkouts WHERE id = :id")
    suspend fun byId(id: Long): CheckoutEntity?

    @Insert
    suspend fun insert(c: CheckoutEntity): Long

    @Update
    suspend fun update(c: CheckoutEntity)

    @Query("SELECT * FROM tenders WHERE checkoutId = :checkoutId ORDER BY seq")
    suspend fun tenders(checkoutId: Long): List<TenderEntity>

    @Query("SELECT * FROM tenders WHERE id = :id")
    suspend fun tender(id: Long): TenderEntity?

    @Query("SELECT * FROM tenders WHERE cardRef = :ref")
    suspend fun tenderByRef(ref: String): TenderEntity?

    @Insert
    suspend fun insertTender(t: TenderEntity): Long

    @Update
    suspend fun updateTender(t: TenderEntity)

    @Transaction
    @Query("SELECT * FROM checkouts WHERE status = 'OPEN' ORDER BY id LIMIT 1")
    fun observeOpen(): Flow<CheckoutWithTenders?>
}

@Dao
interface OrderDao {
    @Query("SELECT COALESCE(MAX(receiptSeq), 0) FROM orders WHERE businessDate = :businessDate")
    suspend fun maxReceiptSeq(businessDate: String): Int

    @Insert
    suspend fun insert(o: OrderEntity): Long

    @Insert
    suspend fun insertLines(lines: List<OrderLineEntity>)

    @Insert
    suspend fun insertPayments(payments: List<PaymentEntity>)

    @Query("SELECT * FROM orders WHERE id = :id")
    suspend fun byId(id: Long): OrderEntity?

    @Query("SELECT * FROM orders WHERE clientOrderId = :clientOrderId")
    suspend fun byClientId(clientOrderId: String): OrderEntity?

    @Update
    suspend fun update(o: OrderEntity)

    @Query("SELECT * FROM orders WHERE status = :status ORDER BY id ASC LIMIT 1")
    suspend fun oldest(status: String): OrderEntity?

    @Query("SELECT * FROM orders WHERE status = :status ORDER BY id ASC")
    suspend fun withStatus(status: String): List<OrderEntity>

    @Query("SELECT * FROM orders ORDER BY id DESC")
    fun observeAll(): Flow<List<OrderEntity>>

    @Transaction
    @Query("SELECT * FROM orders WHERE businessDate = :businessDate ORDER BY id ASC")
    fun observeDay(businessDate: String): Flow<List<OrderWithRelations>>

    @Query("SELECT DISTINCT businessDate FROM orders ORDER BY businessDate DESC")
    fun observeBusinessDates(): Flow<List<String>>

    @Transaction
    @Query("SELECT * FROM orders WHERE id = :id")
    suspend fun details(id: Long): OrderWithRelations?
}

@Dao
interface CatalogDao {
    @Query("SELECT * FROM catalog_cache WHERE id = 1")
    suspend fun get(): CatalogCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(c: CatalogCacheEntity)
}

@Database(
    entities = [
        CheckoutEntity::class, TenderEntity::class, OrderEntity::class,
        OrderLineEntity::class, PaymentEntity::class, CatalogCacheEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class PosDatabase : RoomDatabase() {
    abstract fun checkoutDao(): CheckoutDao
    abstract fun orderDao(): OrderDao
    abstract fun catalogDao(): CatalogDao
}
