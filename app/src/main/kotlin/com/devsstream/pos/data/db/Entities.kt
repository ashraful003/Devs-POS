package com.devsstream.pos.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(
    tableName = "checkouts",
    indices = [Index(value = ["clientOrderId"], unique = true), Index("status")],
)
data class CheckoutEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val clientOrderId: String,
    val status: String,
    val lockedAtEpochMs: Long,
    val timezone: String,
    val businessDate: String,
    val catalogVersion: Int,
    val couponCode: String?,
    val payable: Long,
    val breakdownJson: String,
    val createdAtDeviceMs: Long,
    val orderId: Long?,
)

@Entity(
    tableName = "tenders",
    foreignKeys = [ForeignKey(CheckoutEntity::class, parentColumns = ["id"], childColumns = ["checkoutId"])],
    indices = [Index("checkoutId"), Index(value = ["cardRef"], unique = true)],
)
data class TenderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val checkoutId: Long,
    val seq: Int,
    val method: String,
    val state: String,
    val amount: Long,
    val tendered: Long?,
    val change: Long?,
    val cardRef: String?,
    val authCode: String?,
    val note: String?,
    val createdAtDeviceMs: Long,
    val updatedAtDeviceMs: Long,
)

@Entity(
    tableName = "orders",
    indices = [
        Index(value = ["clientOrderId"], unique = true),
        Index(value = ["receiptNo"], unique = true),
        Index(value = ["businessDate", "receiptSeq"], unique = true),
        Index("status"),
    ],
)
data class OrderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val clientOrderId: String,
    val receiptNo: String,
    val receiptSeq: Int,
    val businessDate: String,
    val createdAtServerMs: Long,
    val createdAtDeviceMs: Long,
    val catalogVersion: Int,
    val couponCode: String?,
    val grossTotal: Long,
    val subtotal: Long,
    val orderDiscount: Long,
    val discountedSubtotal: Long,
    val vat: Long,
    val payable: Long,
    val breakdownJson: String,
    val payloadJson: String,
    val status: String,
    val syncAttempts: Int,
    val lastError: String?,
    val serverOrderNo: String?,
    val serverDuplicate: Boolean?,
    val syncedAtServerMs: Long?,
    val isSeed: Boolean,
)

@Entity(
    tableName = "order_lines",
    foreignKeys = [ForeignKey(OrderEntity::class, parentColumns = ["id"], childColumns = ["orderId"])],
    indices = [Index("orderId")],
)
data class OrderLineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val orderId: Long,
    val position: Int,
    val productId: String,
    val productName: String,
    val category: String,
    val sizeId: String?,
    val sizeName: String?,
    val quantity: Int,
    val unitPrice: Long,
    val lineTotal: Long,
    val freeUnits: Int,
    val bundleDiscount: Long,
    val timedDiscount: Long,
    val optionsJson: String,
)

@Entity(
    tableName = "payments",
    foreignKeys = [ForeignKey(OrderEntity::class, parentColumns = ["id"], childColumns = ["orderId"])],
    indices = [Index("orderId")],
)
data class PaymentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val orderId: Long,
    val seq: Int,
    val method: String,
    val amount: Long,
    val tendered: Long?,
    val change: Long?,
    val cardRef: String?,
    val authCode: String?,
)

@Entity(tableName = "catalog_cache")
data class CatalogCacheEntity(
    @PrimaryKey val id: Int = 1,
    val version: Int,
    @ColumnInfo(name = "json") val json: String,
)

data class CheckoutWithTenders(
    @Embedded val checkout: CheckoutEntity,
    @Relation(parentColumn = "id", entityColumn = "checkoutId") val tenders: List<TenderEntity>,
)

data class OrderWithRelations(
    @Embedded val order: OrderEntity,
    @Relation(parentColumn = "id", entityColumn = "orderId") val lines: List<OrderLineEntity>,
    @Relation(parentColumn = "id", entityColumn = "orderId") val payments: List<PaymentEntity>,
)
