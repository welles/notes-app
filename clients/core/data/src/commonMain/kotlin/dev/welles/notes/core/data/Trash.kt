package dev.welles.notes.core.data

import dev.welles.notes.core.model.SyncTime
import kotlin.math.ceil
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject

/**
 * An entity type whose deleted entities show in the app's trash (registered by its module in Koin). As on the server
 * (`AddTrash`): [include] leaves out deletions that are not a user's "delete" (a bought shopping item, an empty sticky),
 * [blocked] refuses a restore that would break a rule of the module and says why.
 */
class TrashSource(
    val entityType: String,
    val kind: String,
    val title: (JsonObject) -> String,
    val include: (JsonObject) -> Boolean = { true },
    val detail: (JsonObject) -> String? = { null },
    val blocked: suspend (JsonObject) -> String? = { null },
)

/** One deleted entity as the trash shows it; [context] is the name of its context (null without one). */
data class TrashEntry(
    val entityType: String,
    val id: String,
    val kind: String,
    val title: String,
    val detail: String?,
    val context: String?,
    val deletedAt: String,
)

sealed interface TrashRestore {
    data object Restored : TrashRestore
    /** Restored elsewhere meanwhile, or older than [Trash.RETENTION]. */
    data object NotInTrash : TrashRestore
    data class Blocked(val reason: String) : TrashRestore
}

/**
 * The app's trash: what was deleted on any device in the last [RETENTION] days, from the tombstones every device keeps
 * anyway (with the full data). Restoring is an ordinary local change (synced like any edit; the server brings a deleted
 * context back with it). Same rules as the server's `TrashService`.
 */
class Trash(
    private val store: LocalStore,
    sources: List<TrashSource>,
    private val clock: Clock = Clock.System,
) {
    private val sources = sources.filter { store.handlerOrNull(it.entityType) != null }

    /** Whether the app has anything that can go to the trash. */
    val available: Boolean get() = sources.isNotEmpty()

    /** The trash, most recently deleted first: what was deleted in the last 30 days. */
    fun entries(): Flow<List<TrashEntry>> {
        if (sources.isEmpty()) return flowOf(emptyList())
        // The cutoff is taken anew each time the flow is collected (a screen opened again in a long-running app), and
        // every emission drops what has aged out meanwhile.
        return flow {
            val since = SyncTime.format(clock.now() - RETENTION)
            val flows = sources.map { source ->
                store.handler(source.entityType).deletedSince(since).map { records ->
                    records.filter { source.include(it.data) }.map { source to it }
                }
            }
            emitAll(combine(flows) { lists -> lists.toList().flatten() }.map { found ->
                val cutoff = SyncTime.format(clock.now() - RETENTION)
                found.map { (source, record) ->
                    TrashEntry(
                        entityType = source.entityType,
                        id = record.id,
                        kind = source.kind,
                        title = source.title(record.data),
                        detail = source.detail(record.data)?.takeIf { it.isNotBlank() },
                        context = contextName(source, record),
                        deletedAt = record.data.str("deletedAt") ?: record.data.str("modifiedAt") ?: "",
                    )
                }.filter { it.deletedAt >= cutoff }
                    .sortedWith(compareByDescending<TrashEntry> { it.deletedAt }.thenBy { it.title.lowercase() })
            })
        }
    }

    /** Brings the entity back unless it left the trash meanwhile or its module refuses. */
    suspend fun restore(entityType: String, id: String): TrashRestore {
        val source = sources.firstOrNull { it.entityType == entityType } ?: return TrashRestore.NotInTrash
        // Checked and restored in one local transaction, so nothing (an add of the same product, a sync pull) lands between.
        return store.batch {
            val record = store.handler(entityType).get(id)
            val deletedAt = record?.data?.str("deletedAt")
            if (record == null || !record.deleted || deletedAt == null || deletedAt < SyncTime.format(clock.now() - RETENTION) || !source.include(record.data))
                return@batch TrashRestore.NotInTrash
            source.blocked(record.data)?.let { return@batch TrashRestore.Blocked(it) }
            // A deleted context comes back with it (as the server does), so the entity is not invisible until the next sync.
            val contextType = store.handler(entityType).contextType
            val context = record.contextId?.let { c -> contextType?.let { store.handlerOrNull(it)?.get(c) } }
            if (context != null && context.deleted) change(contextType!!, context.id, emptyMap())
            change(entityType, id, emptyMap())
            TrashRestore.Restored
        }
    }

    /** Whole days an entry deleted at [deletedAt] still stays (1 to 30). */
    fun daysLeft(deletedAt: String): Int {
        val left = runCatching { SyncTime.parse(deletedAt) + RETENTION - clock.now() }.getOrNull() ?: return 1
        return ceil(left.inWholeMilliseconds / 86_400_000.0).toInt().coerceIn(1, RETENTION.inWholeDays.toInt())
    }

    private suspend fun contextName(source: TrashSource, record: LocalRecord): String? {
        val contextType = store.handler(source.entityType).contextType ?: return null
        val contextId = record.contextId ?: return null
        return store.handlerOrNull(contextType)?.get(contextId)?.data?.str("name")
    }

    companion object {
        /** How long deleted things stay in the trash (as on the server). */
        val RETENTION = 30.days

        private val LEADING_MARK = Regex("""^(?:#{1,6}\s+|>\s*)?(?:(?:[-*+]|\d+[.)])\s+)?(?:\[[ xX]\]\s+)?""")

        /** A short title from free text: first non-empty line without heading, list, quote or checkbox mark, at most 80 characters (as the server). */
        fun firstLine(text: String?): String {
            val line = (text ?: "").split('\n').map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
            val clean = LEADING_MARK.replace(line, "").trim()
            return if (clean.length <= 80) clean else clean.take(79).trimEnd() + "…"
        }
    }
}

/** Deleted contexts of [type] in the trash (the default one cannot be deleted). */
fun contextTrash(type: String) = TrashSource(type, "Kontext", { it.str("name") ?: "" })
