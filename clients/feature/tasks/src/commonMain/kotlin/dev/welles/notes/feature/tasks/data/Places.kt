package dev.welles.notes.feature.tasks.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.data.LocalRecord
import dev.welles.notes.core.data.asDeletedRecords
import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.double
import dev.welles.notes.core.data.jsonOf
import dev.welles.notes.core.data.str
import dev.welles.notes.core.model.NotesJson
import kotlin.math.roundToLong
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

const val PLACE_TYPE = "tasks.place"

/** A place for reminders (`tasks.place`), not in a context. Columns are a projection of [rawData]. */
@Entity(tableName = "tasks_place")
data class PlaceEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** WGS 84; both or neither (not set yet). */
    val latitude: Double?,
    val longitude: Double?,
    /** Metres; null = [Place.DEFAULT_RADIUS]. */
    val radius: Int?,
    val address: String?,
    val position: Double,
    val createdAt: String,
    val modifiedAt: String,
    val deletedAt: String?,
    val version: Long,
    val rawData: String,
)

@Dao
interface PlaceDao {
    @Query("SELECT * FROM tasks_place WHERE deletedAt IS NOT NULL AND deletedAt >= :since")
    fun observeDeletedSince(since: String): Flow<List<PlaceEntity>>

    @Query("SELECT * FROM tasks_place WHERE deletedAt IS NULL ORDER BY position, createdAt, id")
    fun observeAll(): Flow<List<PlaceEntity>>

    @Query("SELECT * FROM tasks_place WHERE deletedAt IS NULL ORDER BY position, createdAt, id")
    suspend fun all(): List<PlaceEntity>

    @Query("SELECT * FROM tasks_place WHERE id = :id")
    suspend fun get(id: String): PlaceEntity?

    @Upsert
    suspend fun upsert(entity: PlaceEntity)

    @Query("DELETE FROM tasks_place WHERE id NOT IN (:keep)")
    suspend fun deleteAllExcept(keep: List<String>)
}

data class Place(
    val id: String,
    val name: String,
    val latitude: Double?,
    val longitude: Double?,
    val radius: Int?,
    val address: String?,
    val position: Double,
) {
    /** Has coordinates: reminders on it can come. */
    val isSet: Boolean get() = latitude != null && longitude != null

    val radiusOrDefault: Int get() = radius ?: DEFAULT_RADIUS

    companion object {
        const val DEFAULT_RADIUS = 150
        const val MIN_RADIUS = 50
        const val MAX_RADIUS = 10_000
        const val MAX_NAME = 100
        const val MAX_ADDRESS = 500

        /** Suggested when one is added. */
        val SUGGESTIONS = listOf("Zuhause", "Arbeit")

        /** The usual radii to pick from. */
        val RADII = listOf(50, 100, 150, 200, 300, 500, 1000, 2000, 5000)
    }
}

fun PlaceEntity.toModel() = Place(id, name, latitude, longitude, radius, address, position)

class PlaceHandler(private val dao: PlaceDao) : LocalEntityHandler {
    override val entityType = PLACE_TYPE
    override val contextScoped = false

    override fun deletedSince(since: String) = dao.observeDeletedSince(since).asDeletedRecords({ it.id }, { it.version }, { it.rawData })
    override suspend fun get(id: String) = dao.get(id)?.let {
        LocalRecord(it.id, it.version, it.deletedAt != null, NotesJson.decodeFromString(JsonObject.serializer(), it.rawData))
    }

    override suspend fun put(record: LocalRecord) {
        val d = record.data
        val lat = number(d["latitude"])?.takeIf { it in -90.0..90.0 }
        val lon = number(d["longitude"])?.takeIf { it in -180.0..180.0 }
        val pair = lat != null && lon != null
        dao.upsert(
            PlaceEntity(
                id = record.id,
                name = d.str("name") ?: "",
                latitude = lat.takeIf { pair },
                longitude = lon.takeIf { pair },
                radius = number(d["radius"])?.takeIf { it >= Place.MIN_RADIUS && it <= Place.MAX_RADIUS }?.toInt(),
                address = d.str("address")?.takeIf { it.isNotBlank() },
                position = d.double("position"),
                createdAt = d.str("createdAt") ?: "",
                modifiedAt = d.str("modifiedAt") ?: "",
                deletedAt = if (record.deleted) d.str("deletedAt") ?: d.str("modifiedAt") ?: "" else null,
                version = record.version,
                rawData = NotesJson.encodeToString(JsonObject.serializer(), d),
            ),
        )
    }

    override suspend fun idsInContext(contextId: String) = emptyList<String>()
    override suspend fun deleteAllExcept(keep: List<String>) = dao.deleteAllExcept(keep)

    private fun number(e: JsonElement?): Double? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
}

/** Places for reminders. Every write goes through [LocalStore]. */
class PlaceRepository(private val dao: PlaceDao, private val store: LocalStore) {
    fun all(): Flow<List<Place>> = dao.observeAll().map { l -> l.map { it.toModel() } }

    suspend fun list(): List<Place> = dao.all().map { it.toModel() }

    /** A new place at the end, not set yet; null if [name] is blank. */
    suspend fun create(name: String): String? {
        val clean = name.trim().take(Place.MAX_NAME).trim()
        if (clean.isEmpty()) return null
        val last = dao.all().maxOfOrNull { it.position }
        return store.create(
            PLACE_TYPE,
            jsonOf("name" to clean, "latitude" to null, "longitude" to null, "radius" to null, "address" to null, "position" to (last?.plus(1) ?: 0.0)),
        )
    }

    suspend fun rename(id: String, name: String) {
        val clean = name.trim().take(Place.MAX_NAME).trim()
        if (clean.isNotEmpty()) change(id, mapOf("name" to JsonPrimitive(clean)))
    }

    /** Coordinates (rounded to about 1 m), or none: then it is not set. The address becomes [address] (none: the old one no longer fits). */
    suspend fun setLocation(id: String, latitude: Double?, longitude: Double?, address: String? = null) {
        val set = latitude != null && longitude != null
        change(id, buildMap {
            put("latitude", if (set) JsonPrimitive(round(latitude!!.coerceIn(-90.0, 90.0))) else JsonNull)
            put("longitude", if (set) JsonPrimitive(round(longitude!!.coerceIn(-180.0, 180.0))) else JsonNull)
            put("address", address?.trim()?.takeIf { it.isNotEmpty() }?.take(Place.MAX_ADDRESS)?.let(::JsonPrimitive) ?: JsonNull)
        })
    }

    suspend fun setRadius(id: String, radius: Int?) =
        change(id, mapOf("radius" to (radius?.coerceIn(Place.MIN_RADIUS, Place.MAX_RADIUS)?.let(::JsonPrimitive) ?: JsonNull)))

    suspend fun setAddress(id: String, address: String?) =
        change(id, mapOf("address" to (address?.trim()?.takeIf { it.isNotEmpty() }?.take(Place.MAX_ADDRESS)?.let(::JsonPrimitive) ?: JsonNull)))

    /** The places in this order. */
    suspend fun reorder(order: List<String>) {
        val places = dao.all().associateBy { it.id }
        store.batch {
            order.forEachIndexed { i, id ->
                val p = places[id] ?: return@forEachIndexed
                if (p.position != i.toDouble()) change(PLACE_TYPE, id, mapOf("position" to JsonPrimitive(i.toDouble())))
            }
        }
    }

    /** Reminders on it rest until it is restored. */
    suspend fun delete(id: String) = store.delete(PLACE_TYPE, id)
    suspend fun restore(id: String) = store.restore(PLACE_TYPE, id)

    private suspend fun change(id: String, patch: Map<String, JsonElement>) {
        if (dao.get(id)?.takeIf { it.deletedAt == null } == null) return
        store.change(PLACE_TYPE, id, patch)
    }

    private fun round(v: Double) = (v * 1_000_000).roundToLong() / 1_000_000.0
}
