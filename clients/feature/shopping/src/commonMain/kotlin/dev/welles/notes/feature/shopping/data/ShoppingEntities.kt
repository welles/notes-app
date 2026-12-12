package dev.welles.notes.feature.shopping.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.data.LocalRecord
import dev.welles.notes.core.data.asDeletedRecords
import dev.welles.notes.core.data.double
import dev.welles.notes.core.data.long
import dev.welles.notes.core.data.str
import dev.welles.notes.core.model.NotesJson
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

const val ITEM_TYPE = "shopping.item"
const val PRODUCT_TYPE = "shopping.product"
const val STORE_TYPE = "shopping.store"

/** An entry on the list. Columns are a projection of [rawData] (full JSON incl. fields of newer versions). */
@Entity(tableName = "shopping_item")
data class ShoppingItemEntity(
    @PrimaryKey val id: String,
    val name: String,
    val quantity: String?,
    /** Stored unchanged, also unknown keys and "none"; see [dev.welles.notes.feature.shopping.ShoppingCategories]. */
    val category: String?,
    val storeId: String?,
    val checkedAt: String?,
    val createdAt: String,
    val modifiedAt: String,
    val deletedAt: String?,
    val version: Long,
    val rawData: String,
)

/** What has been bought before (category, icon, suggestions). The id is derived from the name. */
@Entity(tableName = "shopping_product")
data class ShoppingProductEntity(
    @PrimaryKey val id: String,
    val name: String,
    val category: String?,
    val purchaseCount: Long,
    val lastPurchasedAt: String?,
    val lastStoreId: String?,
    /** SVG drawn by the server's AI; null = none (yet). Added in database version 2. */
    @ColumnInfo(defaultValue = "NULL") val icon: String?,
    val createdAt: String,
    val modifiedAt: String,
    val deletedAt: String?,
    val version: Long,
    val rawData: String,
)

/**
 * For the database update that added [ShoppingProductEntity.icon]: icons synced before sit only in rawData (kept whole), and
 * the products are current, so nothing would pull them again. CASE so broken JSON is skipped instead of failing the update.
 */
const val BACKFILL_PRODUCT_ICONS = "UPDATE shopping_product SET icon = json_extract(rawData, '\$.icon') " +
    "WHERE icon IS NULL AND CASE WHEN json_valid(rawData) THEN json_type(rawData, '\$.icon') = 'text' ELSE 0 END"

/**
 * For the database update that dropped the emoji (version 3): out of the kept JSON too, so this device never sends it
 * again. Broken JSON is left alone.
 */
val DROP_EMOJI_FROM_RAW_DATA = listOf("shopping_item", "shopping_product").map { table ->
    "UPDATE $table SET rawData = json_remove(rawData, '\$.emoji') " +
        "WHERE CASE WHEN json_valid(rawData) THEN json_type(rawData, '\$.emoji') IS NOT NULL ELSE 0 END"
}

@Entity(tableName = "shopping_store")
data class ShoppingStoreEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** Accent colour name; unknown values are kept. */
    val color: String?,
    val position: Double,
    val createdAt: String,
    val modifiedAt: String,
    val deletedAt: String?,
    val version: Long,
    val rawData: String,
)

@Dao
interface ShoppingItemDao {
    @Query("SELECT * FROM shopping_item WHERE deletedAt IS NOT NULL AND deletedAt >= :since")
    fun observeDeletedSince(since: String): Flow<List<ShoppingItemEntity>>

    @Query("SELECT * FROM shopping_item WHERE deletedAt IS NULL ORDER BY createdAt")
    fun observeAll(): Flow<List<ShoppingItemEntity>>

    @Query("SELECT * FROM shopping_item WHERE deletedAt IS NULL ORDER BY createdAt")
    suspend fun all(): List<ShoppingItemEntity>

    @Query("SELECT * FROM shopping_item WHERE id = :id")
    suspend fun get(id: String): ShoppingItemEntity?

    @Upsert
    suspend fun upsert(entity: ShoppingItemEntity)

    @Query("DELETE FROM shopping_item WHERE id NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<String>)
}

@Dao
interface ShoppingProductDao {
    @Query("SELECT * FROM shopping_product WHERE deletedAt IS NOT NULL AND deletedAt >= :since")
    fun observeDeletedSince(since: String): Flow<List<ShoppingProductEntity>>

    @Query("SELECT * FROM shopping_product WHERE deletedAt IS NULL")
    fun observeAll(): Flow<List<ShoppingProductEntity>>

    @Query("SELECT * FROM shopping_product")
    suspend fun allIncludingDeleted(): List<ShoppingProductEntity>

    @Query("SELECT * FROM shopping_product WHERE id = :id")
    suspend fun get(id: String): ShoppingProductEntity?

    @Upsert
    suspend fun upsert(entity: ShoppingProductEntity)

    @Query("DELETE FROM shopping_product WHERE id NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<String>)
}

@Dao
interface ShoppingStoreDao {
    @Query("SELECT * FROM shopping_store WHERE deletedAt IS NOT NULL AND deletedAt >= :since")
    fun observeDeletedSince(since: String): Flow<List<ShoppingStoreEntity>>

    @Query("SELECT * FROM shopping_store WHERE deletedAt IS NULL ORDER BY position, createdAt")
    fun observeAll(): Flow<List<ShoppingStoreEntity>>

    @Query("SELECT * FROM shopping_store WHERE id = :id")
    suspend fun get(id: String): ShoppingStoreEntity?

    @Upsert
    suspend fun upsert(entity: ShoppingStoreEntity)

    @Query("DELETE FROM shopping_store WHERE id NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<String>)
}

data class ShoppingItem(
    val id: String,
    val name: String,
    val quantity: String?,
    val category: String?,
    val storeId: String?,
    val checkedAt: String?,
    val createdAt: String,
) {
    val checked: Boolean get() = checkedAt != null
}

data class ShoppingProduct(
    val id: String,
    val name: String,
    val category: String?,
    val purchaseCount: Long,
    val lastPurchasedAt: String?,
    val lastStoreId: String?,
    val deleted: Boolean,
    /** SVG (see [ShoppingProductEntity.icon]). */
    val icon: String? = null,
)

data class ShoppingStore(val id: String, val name: String, val color: String?, val position: Double)

fun ShoppingItemEntity.toModel() = ShoppingItem(id, name, quantity, category, storeId, checkedAt, createdAt)
fun ShoppingProductEntity.toModel() = ShoppingProduct(id, name, category, purchaseCount, lastPurchasedAt, lastStoreId, deletedAt != null, icon)
fun ShoppingStoreEntity.toModel() = ShoppingStore(id, name, color, position)

private fun JsonObject.raw() = NotesJson.encodeToString(JsonObject.serializer(), this)
private fun String.json() = NotesJson.decodeFromString(JsonObject.serializer(), this)
private fun LocalRecord.deletedAt() = if (deleted) data.str("deletedAt") ?: data.str("modifiedAt") ?: "" else null

/** The shopping list has no contexts: there is one list. */
abstract class ShoppingHandler : LocalEntityHandler {
    override val contextScoped = false
    override suspend fun idsInContext(contextId: String) = emptyList<String>()
}

class ShoppingItemHandler(private val dao: ShoppingItemDao) : ShoppingHandler() {
    override val entityType = ITEM_TYPE
    override fun deletedSince(since: String) = dao.observeDeletedSince(since).asDeletedRecords({ it.id }, { it.version }, { it.rawData })
    override suspend fun get(id: String) = dao.get(id)?.let { LocalRecord(it.id, it.version, it.deletedAt != null, it.rawData.json()) }
    override suspend fun deleteAllExcept(keep: List<String>) = dao.deleteAllExcept(keep)
    override suspend fun put(record: LocalRecord) {
        val d = record.data
        dao.upsert(
            ShoppingItemEntity(
                id = record.id,
                name = d.str("name") ?: "",
                quantity = d.str("quantity"),
                category = d.str("category"),
                storeId = d.str("storeId"),
                checkedAt = d.str("checkedAt"),
                createdAt = d.str("createdAt") ?: "",
                modifiedAt = d.str("modifiedAt") ?: "",
                deletedAt = record.deletedAt(),
                version = record.version,
                rawData = d.raw(),
            ),
        )
    }
}

class ShoppingProductHandler(private val dao: ShoppingProductDao) : ShoppingHandler() {
    override val entityType = PRODUCT_TYPE
    override fun deletedSince(since: String) = dao.observeDeletedSince(since).asDeletedRecords({ it.id }, { it.version }, { it.rawData })
    override suspend fun get(id: String) = dao.get(id)?.let { LocalRecord(it.id, it.version, it.deletedAt != null, it.rawData.json()) }
    override suspend fun deleteAllExcept(keep: List<String>) = dao.deleteAllExcept(keep)
    override suspend fun put(record: LocalRecord) {
        val d = record.data
        dao.upsert(
            ShoppingProductEntity(
                id = record.id,
                name = d.str("name") ?: "",
                category = d.str("category"),
                purchaseCount = d.long("purchaseCount"),
                lastPurchasedAt = d.str("lastPurchasedAt"),
                lastStoreId = d.str("lastStoreId"),
                icon = d.str("icon"),
                createdAt = d.str("createdAt") ?: "",
                modifiedAt = d.str("modifiedAt") ?: "",
                deletedAt = record.deletedAt(),
                version = record.version,
                rawData = d.raw(),
            ),
        )
    }
}

class ShoppingStoreHandler(private val dao: ShoppingStoreDao) : ShoppingHandler() {
    override val entityType = STORE_TYPE
    override fun deletedSince(since: String) = dao.observeDeletedSince(since).asDeletedRecords({ it.id }, { it.version }, { it.rawData })
    override suspend fun get(id: String) = dao.get(id)?.let { LocalRecord(it.id, it.version, it.deletedAt != null, it.rawData.json()) }
    override suspend fun deleteAllExcept(keep: List<String>) = dao.deleteAllExcept(keep)
    override suspend fun put(record: LocalRecord) {
        val d = record.data
        dao.upsert(
            ShoppingStoreEntity(
                id = record.id,
                name = d.str("name") ?: "",
                color = d.str("color"),
                position = d.double("position"),
                createdAt = d.str("createdAt") ?: "",
                modifiedAt = d.str("modifiedAt") ?: "",
                deletedAt = record.deletedAt(),
                version = record.version,
                rawData = d.raw(),
            ),
        )
    }
}
