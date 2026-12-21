package dev.welles.notes.feature.checklists.data

import dev.welles.notes.core.data.LocalStore
import dev.welles.notes.core.data.jsonOf
import dev.welles.notes.core.model.SyncTime
import kotlin.math.abs
import kotlin.time.Clock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

data class Template(val id: String, val contextId: String, val title: String, val icon: String?, val position: Double)

data class Run(val id: String, val contextId: String, val templateId: String?, val title: String, val icon: String?, val createdAt: String)

data class Section(val id: String, val templateId: String?, val runId: String?, val templateSectionId: String?, val title: String, val position: Double, val createdAt: String)

data class Item(
    val id: String,
    val templateId: String?,
    val runId: String?,
    val sectionId: String?,
    val templateItemId: String?,
    val title: String,
    val note: String?,
    val position: Double,
    /** As stored; [ChecklistStates.known] for what this version shows. */
    val state: String?,
    val checkedAt: String?,
    val createdAt: String,
) {
    val checked: Boolean get() = ChecklistStates.checked(state)
}

fun TemplateEntity.toModel() = Template(id, contextId, title, icon, position)
fun RunEntity.toModel() = Run(id, contextId, templateId, title, icon, createdAt)
fun SectionEntity.toModel() = Section(id, templateId, runId, templateSectionId, title, position, createdAt)
fun ItemEntity.toModel() = Item(id, templateId, runId, sectionId, templateItemId, title, note, position, state, checkedAt, createdAt)

/** Points without a section (or whose section is gone) come first, [section] null. */
data class Group(val section: Section?, val items: List<Item>) {
    val checked: Int get() = items.count { it.checked }
}

/** The drawn icons of texts by [ChecklistText.iconId]. */
data class TextIcons(val byId: Map<String, String>) {
    private val cache = mutableMapOf<String, String>()

    fun of(title: String): String? = byId[cache.getOrPut(title) { ChecklistText.iconId(title) }]
}

data class RunSummary(val run: Run, val checked: Int, val total: Int)

data class Overview(val runs: List<RunSummary>, val templates: List<Template>)

data class TemplateTree(val template: Template, val groups: List<Group>, val icons: TextIcons)

/** A run, its template if that still exists, and the template's living points by id (to tell counterparts). */
data class RunTree(val run: Run, val template: Template?, val groups: List<Group>, val templateItems: Map<String, Item>, val icons: TextIcons) {
    val checked: Int get() = groups.sumOf { it.checked }
    val total: Int get() = groups.sumOf { it.items.size }

    fun counterpartOf(item: Item): Item? = item.templateItemId?.let { templateItems[it] }

    fun differsFromTemplate(item: Item): Boolean = counterpartOf(item)?.let { it.title != item.title || it.note != item.note } == true
}

/** Where sections and points belong: a template or a run. */
data class Parent(val templateId: String?, val runId: String?) {
    companion object {
        fun template(id: String) = Parent(id, null)
        fun run(id: String) = Parent(null, id)
    }
}

/** A point's state before a tick, to undo it. */
data class Tick(val itemId: String, val state: String?, val checkedAt: String?)

/** Orders sections and points as everywhere: by position, then by creation. */
fun group(sections: List<Section>, items: List<Item>): List<Group> {
    val ordered = sections.sortedWith(compareBy({ it.position }, { it.createdAt }))
    val known = ordered.map { it.id }.toSet()
    val bySection = items.groupBy { it.sectionId?.takeIf { s -> s in known } }
        .mapValues { (_, list) -> list.sortedWith(compareBy({ it.position }, { it.createdAt })) }
    return buildList {
        bySection[null]?.let { add(Group(null, it)) }
        ordered.forEach { add(Group(it, bySection[it.id] ?: emptyList())) }
    }
}

/**
 * Checklist operations on this device. Every write goes through [LocalStore] (raw JSON merge + outbox), in one batch
 * per action, parents before children, with the same rules as the server (`ChecklistsService`): a run is a copy of the
 * template, "auch in Vorlage" puts a point after the counterpart of the one before it, closing a run deletes it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChecklistRepository(
    private val templates: TemplateDao,
    private val runs: RunDao,
    private val sections: SectionDao,
    private val items: ItemDao,
    private val icons: IconDao,
    private val store: LocalStore,
    private val clock: Clock = Clock.System,
) {
    private val drawn: Flow<TextIcons> = icons.observeDrawn().map { rows -> TextIcons(rows.associate { it.id to it.icon }) }

    // ---- Reading ---------------------------------------------------------------------------------------------------

    fun overview(contextId: String): Flow<Overview> =
        combine(templates.observeIn(contextId), runs.observeIn(contextId), runs.observeCounts()) { t, r, counts ->
            val byRun = counts.associateBy { it.runId }
            Overview(r.map { RunSummary(it.toModel(), byRun[it.id]?.checked ?: 0, byRun[it.id]?.total ?: 0) }, t.map { it.toModel() })
        }

    /** A living template with its sections and points; null when it is gone. */
    fun templateTree(id: String): Flow<TemplateTree?> =
        combine(templates.observe(id), sections.observeOfTemplate(id), items.observeOfTemplate(id), drawn) { t, s, i, icons ->
            t?.takeIf { it.deletedAt == null }?.let { TemplateTree(it.toModel(), group(s.map { x -> x.toModel() }, i.map { x -> x.toModel() }), icons) }
        }

    /** A living run with its sections and points, and its template while that lives; null when it is gone. */
    fun runTree(id: String): Flow<RunTree?> = runs.observe(id).flatMapLatest { run ->
        val living = run?.takeIf { it.deletedAt == null } ?: return@flatMapLatest flowOf(null)
        val template: Flow<Pair<Template?, Map<String, Item>>> = living.templateId?.let { tid ->
            combine(templates.observe(tid), items.observeOfTemplate(tid)) { t, i ->
                t?.takeIf { it.deletedAt == null }?.toModel()?.let { it to i.associate { x -> x.id to x.toModel() } } ?: (null to emptyMap())
            }
        } ?: flowOf(null to emptyMap())
        combine(sections.observeOfRun(id), items.observeOfRun(id), drawn, template) { s, i, icons, (t, tItems) ->
            RunTree(living.toModel(), t, group(s.map { it.toModel() }, i.map { it.toModel() }), tItems, icons)
        }
    }

    private suspend fun groupsOf(parent: Parent): List<Group> = when {
        parent.templateId != null -> group(sections.listOfTemplate(parent.templateId).map { it.toModel() }, items.listOfTemplate(parent.templateId).map { it.toModel() })
        parent.runId != null -> group(sections.listOfRun(parent.runId).map { it.toModel() }, items.listOfRun(parent.runId).map { it.toModel() })
        else -> emptyList()
    }

    /** A living run (e.g. to know its context), null when it is gone. */
    suspend fun run(id: String): Run? = livingRun(id)?.toModel()

    /** A point as stored now (also of a template), null when it is gone. */
    suspend fun item(id: String): Item? = items.get(id)?.takeIf { it.deletedAt == null }?.toModel()

    private suspend fun livingTemplate(id: String?) = id?.let { templates.get(it) }?.takeIf { it.deletedAt == null }
    private suspend fun livingRun(id: String?) = id?.let { runs.get(it) }?.takeIf { it.deletedAt == null }

    /**
     * Changes whenever something a widget shows changes: a run, a point or section of a run (title, state, place,
     * deleted) or an icon. Rows compare by their version and time of change, so a rename or a switch from done to
     * "nicht zutreffend" counts too.
     */
    fun changes(): Flow<Int> = combine(runs.observeAll(), sections.observeOfRuns(), items.observeOfRuns(), icons.observeDrawn()) { r, s, i, ic ->
        listOf(
            r.map { it.id to it.modifiedAt + it.version },
            s.map { it.id to it.modifiedAt + it.version },
            i.map { it.id to it.modifiedAt + it.version },
            ic.map { it.id to it.icon.hashCode() },
        ).hashCode()
    }

    // ---- Templates -------------------------------------------------------------------------------------------------

    suspend fun createTemplate(contextId: String, title: String): String = store.batch {
        val position = (templates.listIn(contextId).maxOfOrNull { it.position } ?: -1.0) + 1
        create(TEMPLATE_TYPE, jsonOf("contextId" to contextId, "title" to clean(title), "icon" to null, "position" to position))
    }

    suspend fun renameTemplate(id: String, title: String) {
        val t = livingTemplate(id) ?: return
        if (t.title != clean(title)) store.change(TEMPLATE_TYPE, id, mapOf("title" to JsonPrimitive(clean(title))))
    }

    /** Into another context: only the template, its runs stay where they are. */
    suspend fun moveTemplate(id: String, contextId: String) {
        val t = livingTemplate(id) ?: return
        if (t.contextId == contextId) return
        val position = (templates.listIn(contextId).maxOfOrNull { it.position } ?: -1.0) + 1
        store.change(TEMPLATE_TYPE, id, mapOf("contextId" to JsonPrimitive(contextId), "position" to JsonPrimitive(position)))
    }

    /** One place up (-1) or down (+1) in the context's list. */
    suspend fun moveTemplateBy(id: String, direction: Int) = store.batch {
        val t = livingTemplate(id) ?: return@batch
        val all = templates.listIn(t.contextId)
        val index = all.indexOfFirst { it.id == id }
        val target = index + direction.coerceIn(-1, 1)
        if (index < 0 || target !in all.indices) return@batch
        val others = all.filter { it.id != id }
        // Before the neighbour above, or after the one below.
        val at = if (direction < 0) others.indexOfFirst { it.id == all[target].id } else others.indexOfFirst { it.id == all[target].id } + 1
        val (pos, renumber) = insert(others.map { it.id to it.position }, at)
        renumber.forEach { (rid, p) -> change(TEMPLATE_TYPE, rid, mapOf("position" to JsonPrimitive(p))) }
        change(TEMPLATE_TYPE, id, mapOf("position" to JsonPrimitive(pos)))
    }

    /** Deletes the template (to the trash); its sections and points stay with it, its runs are kept. */
    suspend fun deleteTemplate(id: String) = store.delete(TEMPLATE_TYPE, id)

    // ---- Runs ------------------------------------------------------------------------------------------------------

    /** "Lauf starten": a copy of the template as it is now, nothing ticked off. Null when the template is gone. */
    suspend fun startRun(templateId: String, title: String): String? = store.batch {
        val template = livingTemplate(templateId) ?: return@batch null
        val runId = create(RUN_TYPE, jsonOf("contextId" to template.contextId, "templateId" to templateId, "title" to clean(title), "icon" to template.icon))
        for (g in groupsOf(Parent.template(templateId))) {
            val sectionId = g.section?.let { create(SECTION_TYPE, sectionData(Parent.run(runId), it.title, it.position, it.id)) }
            g.items.forEach { create(ITEM_TYPE, itemData(Parent.run(runId), sectionId, it.title, it.note, it.position, it.id)) }
        }
        runId
    }

    /** "Leerer Lauf". */
    suspend fun createEmptyRun(contextId: String, title: String): String =
        store.create(RUN_TYPE, jsonOf("contextId" to contextId, "templateId" to null, "title" to clean(title), "icon" to null))

    suspend fun renameRun(id: String, title: String) {
        val r = livingRun(id) ?: return
        if (r.title != clean(title)) store.change(RUN_TYPE, id, mapOf("title" to JsonPrimitive(clean(title))))
    }

    /** "Abschließen": deleted, to the trash (it comes back with its ticks). */
    suspend fun closeRun(id: String) = store.delete(RUN_TYPE, id)

    /** "Als Vorlage speichern": a new template from the run, nothing ticked off; the run is linked to it point by point. */
    suspend fun saveAsTemplate(runId: String, title: String): String? = store.batch {
        val run = livingRun(runId) ?: return@batch null
        val position = (templates.listIn(run.contextId).maxOfOrNull { it.position } ?: -1.0) + 1
        val templateId = create(TEMPLATE_TYPE, jsonOf("contextId" to run.contextId, "title" to clean(title), "icon" to run.icon, "position" to position))
        change(RUN_TYPE, runId, mapOf("templateId" to JsonPrimitive(templateId)))
        for (g in groupsOf(Parent.run(runId))) {
            val sectionId = g.section?.let { s ->
                create(SECTION_TYPE, sectionData(Parent.template(templateId), s.title, s.position, null)).also {
                    change(SECTION_TYPE, s.id, mapOf("templateSectionId" to JsonPrimitive(it)))
                }
            }
            g.items.forEach { i ->
                val id = create(ITEM_TYPE, itemData(Parent.template(templateId), sectionId, i.title, i.note, i.position, null))
                change(ITEM_TYPE, i.id, mapOf("templateItemId" to JsonPrimitive(id)))
            }
        }
        templateId
    }

    // ---- Ticking off -----------------------------------------------------------------------------------------------

    /** Sets a point of a run to [state] (null = open again); returns what it was before, null when it is gone or unchanged. */
    suspend fun setState(itemId: String, state: String?): Tick? = store.batch {
        val item = items.get(itemId)?.takeIf { it.deletedAt == null && it.runId != null } ?: return@batch null
        if (item.state == state) return@batch null
        change(ITEM_TYPE, itemId, stateData(state, if (state == null) null else SyncTime.now(clock)))
        Tick(item.id, item.state, item.checkedAt)
    }

    suspend fun undo(ticks: List<Tick>) = store.batch {
        for (t in ticks) {
            val item = items.get(t.itemId)?.takeIf { it.deletedAt == null } ?: continue
            if (item.state != t.state || item.checkedAt != t.checkedAt) change(ITEM_TYPE, t.itemId, stateData(t.state, t.checkedAt))
        }
    }

    /** "Alle offenen: nicht zutreffend" for a section of a run (null = the points above the first section). */
    suspend fun skipOpen(runId: String, sectionId: String?): List<Tick> = store.batch {
        val group = groupsOf(Parent.run(runId)).firstOrNull { it.section?.id == sectionId } ?: return@batch emptyList()
        val now = SyncTime.now(clock)
        group.items.filter { !it.checked }.map { i ->
            change(ITEM_TYPE, i.id, stateData(ChecklistStates.SKIPPED, now))
            Tick(i.id, i.state, i.checkedAt)
        }
    }

    private fun stateData(state: String?, checkedAt: String?): Map<String, JsonElement> =
        mapOf("state" to (state?.let(::JsonPrimitive) ?: JsonNull), "checkedAt" to (checkedAt?.let(::JsonPrimitive) ?: JsonNull))

    // ---- Sections --------------------------------------------------------------------------------------------------

    /** A new section at the end; in a run with [alsoInTemplate] (and a living template) in the template too, linked. */
    suspend fun addSection(parent: Parent, title: String, alsoInTemplate: Boolean = false): String? = store.batch {
        if (!exists(parent)) return@batch null
        val name = clean(title)
        val template = if (alsoInTemplate) livingTemplate(livingRun(parent.runId)?.templateId) else null
        val templateSectionId = template?.let {
            create(SECTION_TYPE, sectionData(Parent.template(it.id), name, endOfSections(Parent.template(it.id)), null))
        }
        create(SECTION_TYPE, sectionData(parent, name, endOfSections(parent), templateSectionId))
    }

    suspend fun renameSection(id: String, title: String) {
        val s = sections.get(id)?.takeIf { it.deletedAt == null } ?: return
        if (s.title != clean(title)) store.change(SECTION_TYPE, id, mapOf("title" to JsonPrimitive(clean(title))))
    }

    /** Deletes a section with its points. */
    suspend fun deleteSection(id: String) = store.batch {
        val s = sections.get(id)?.takeIf { it.deletedAt == null } ?: return@batch
        groupsOf(Parent(s.templateId, s.runId)).firstOrNull { it.section?.id == id }?.items?.forEach { delete(ITEM_TYPE, it.id) }
        delete(SECTION_TYPE, id)
    }

    /** One place up (-1) or down (+1). */
    suspend fun moveSectionBy(id: String, direction: Int) = store.batch {
        val s = sections.get(id)?.takeIf { it.deletedAt == null } ?: return@batch
        val all = groupsOf(Parent(s.templateId, s.runId)).mapNotNull { it.section }
        val index = all.indexOfFirst { it.id == id }
        val target = index + direction.coerceIn(-1, 1)
        if (index < 0 || target !in all.indices) return@batch
        val others = all.filter { it.id != id }
        val at = others.indexOfFirst { it.id == all[target].id } + if (direction < 0) 0 else 1
        val (pos, renumber) = insert(others.map { it.id to it.position }, at)
        renumber.forEach { (rid, p) -> change(SECTION_TYPE, rid, mapOf("position" to JsonPrimitive(p))) }
        change(SECTION_TYPE, id, mapOf("position" to JsonPrimitive(pos)))
    }

    private suspend fun endOfSections(parent: Parent) = (groupsOf(parent).mapNotNull { it.section?.position }.maxOrNull() ?: -1.0) + 1

    // ---- Points ----------------------------------------------------------------------------------------------------

    /**
     * A new point at the end of a section (null = above the first). In a run with [alsoInTemplate] (and a living
     * template) the template gets it too, after the counterpart of the point before it.
     */
    suspend fun addItem(parent: Parent, sectionId: String?, title: String, alsoInTemplate: Boolean = false): String? = store.batch {
        if (!exists(parent)) return@batch null
        val group = groupsOf(parent).firstOrNull { it.section?.id == sectionId }
        if (group == null && sectionId != null) return@batch null
        val list = group?.items ?: emptyList()
        val name = clean(title)
        val template = if (alsoInTemplate) livingTemplate(livingRun(parent.runId)?.templateId) else null
        val templateItemId = template?.let { intoTemplate(parent.runId!!, it.id, group?.section, list, name, null) }
        create(ITEM_TYPE, itemData(parent, sectionId, name, null, (list.lastOrNull()?.position ?: -1.0) + 1, templateItemId))
    }

    suspend fun updateItem(id: String, title: String, note: String?) {
        val i = items.get(id)?.takeIf { it.deletedAt == null } ?: return
        val patch = buildMap<String, JsonElement> {
            if (i.title != clean(title)) put("title", JsonPrimitive(clean(title)))
            val n = note?.trimEnd()?.takeIf { it.isNotBlank() }?.take(MAX_NOTE)
            if (i.note != n) put("note", n?.let(::JsonPrimitive) ?: JsonNull)
        }
        if (patch.isNotEmpty()) store.change(ITEM_TYPE, id, patch)
    }

    suspend fun deleteItem(id: String) = store.delete(ITEM_TYPE, id)

    /** "Rückgängig" after deleting a point. */
    suspend fun restoreItem(id: String) {
        if (items.get(id)?.deletedAt != null) store.restore(ITEM_TYPE, id)
    }

    /** "In Vorlage übernehmen": a point of a run without a counterpart gets one in its template. */
    suspend fun adopt(runItemId: String): Boolean = store.batch {
        val item = items.get(runItemId)?.takeIf { it.deletedAt == null && it.runId != null } ?: return@batch false
        val template = livingTemplate(livingRun(item.runId)?.templateId) ?: return@batch false
        if (item.templateItemId?.let { items.get(it) }?.takeIf { it.deletedAt == null && it.templateId == template.id } != null) return@batch false
        val group = groupsOf(Parent.run(item.runId!!)).first { g -> g.items.any { it.id == runItemId } }
        val before = group.items.takeWhile { it.id != runItemId }
        val id = intoTemplate(item.runId, template.id, group.section, before, item.title, item.note)
        change(ITEM_TYPE, runItemId, mapOf("templateItemId" to JsonPrimitive(id)))
        true
    }

    /** "In Vorlage ändern": the counterpart gets the point's title and note. */
    suspend fun updateInTemplate(runItemId: String): Boolean {
        val (item, counterpart) = counterpart(runItemId) ?: return false
        val patch = buildMap<String, JsonElement> {
            if (counterpart.title != item.title) put("title", JsonPrimitive(item.title))
            if (counterpart.note != item.note) put("note", item.note?.let(::JsonPrimitive) ?: JsonNull)
        }
        if (patch.isEmpty()) return false
        store.change(ITEM_TYPE, counterpart.id, patch)
        return true
    }

    /** "Aus Vorlage entfernen": the counterpart is deleted, the point of the run stays. */
    suspend fun removeFromTemplate(runItemId: String): Boolean {
        val (_, counterpart) = counterpart(runItemId) ?: return false
        store.delete(ITEM_TYPE, counterpart.id)
        return true
    }

    private suspend fun counterpart(runItemId: String): Pair<ItemEntity, ItemEntity>? {
        val item = items.get(runItemId)?.takeIf { it.deletedAt == null && it.runId != null } ?: return null
        val template = livingTemplate(livingRun(item.runId)?.templateId) ?: return null
        val counterpart = item.templateItemId?.let { items.get(it) }?.takeIf { it.deletedAt == null && it.templateId == template.id } ?: return null
        return item to counterpart
    }

    /**
     * Adds a point to the template: into the template's section for [runSection] (made and linked if missing), after the
     * counterpart of the last of [before] that has one there, else at the end of that section. Returns its id.
     */
    private suspend fun LocalStore.Batch.intoTemplate(runId: String, templateId: String, runSection: Section?, before: List<Item>, title: String, note: String?): String {
        val tParent = Parent.template(templateId)
        val tGroups = groupsOf(tParent)
        var tSectionId: String? = null
        if (runSection != null) {
            val linked = runSection.templateSectionId?.takeIf { l -> tGroups.any { it.section?.id == l } }
            tSectionId = linked ?: run {
                val tSections = tGroups.mapNotNull { it.section }
                val runSections = groupsOf(Parent.run(runId)).mapNotNull { it.section }
                val anchor = runSections.takeWhile { it.id != runSection.id }.asReversed()
                    .firstNotNullOfOrNull { s -> tSections.firstOrNull { it.id == s.templateSectionId } }
                val (pos, renumber) = insert(tSections.map { it.id to it.position }, if (anchor == null) 0 else tSections.indexOf(anchor) + 1)
                renumber.forEach { (rid, p) -> change(SECTION_TYPE, rid, mapOf("position" to JsonPrimitive(p))) }
                create(SECTION_TYPE, sectionData(tParent, runSection.title, pos, null)).also {
                    change(SECTION_TYPE, runSection.id, mapOf("templateSectionId" to JsonPrimitive(it)))
                }
            }
        }
        val target = tGroups.firstOrNull { it.section?.id == tSectionId }?.items ?: emptyList()
        val after = before.asReversed().firstNotNullOfOrNull { b -> target.firstOrNull { it.id == b.templateItemId } }
        val (pos, renumber) = insert(target.map { it.id to it.position }, if (after == null) target.size else target.indexOf(after) + 1)
        renumber.forEach { (rid, p) -> change(ITEM_TYPE, rid, mapOf("position" to JsonPrimitive(p))) }
        return create(ITEM_TYPE, itemData(tParent, tSectionId, title, note, pos, null))
    }

    // ---- Helpers ---------------------------------------------------------------------------------------------------

    private suspend fun exists(parent: Parent) = when {
        parent.templateId != null && parent.runId == null -> livingTemplate(parent.templateId) != null
        parent.runId != null && parent.templateId == null -> livingRun(parent.runId) != null
        else -> false
    }

    private fun sectionData(parent: Parent, title: String, position: Double, templateSectionId: String?) = jsonOf(
        "templateId" to parent.templateId, "runId" to parent.runId, "templateSectionId" to templateSectionId,
        "title" to title, "position" to position,
    )

    private fun itemData(parent: Parent, sectionId: String?, title: String, note: String?, position: Double, templateItemId: String?) = jsonOf(
        "templateId" to parent.templateId, "runId" to parent.runId, "sectionId" to sectionId, "templateItemId" to templateItemId,
        "title" to title, "note" to note, "position" to position, "state" to null, "checkedAt" to null,
    )

    companion object {
        private const val MIN_GAP = 1e-6

        fun clean(title: String): String = title.trim().replace('\n', ' ').take(MAX_TITLE).also { require(it.isNotEmpty()) { "Title is empty." } }

        /**
         * A position for something new at [index] among [ordered] (id to position); when the neighbours are too close,
         * all of them are numbered anew (returned) and it gets the place at [index].
         */
        fun insert(ordered: List<Pair<String, Double>>, index: Int): Pair<Double, List<Pair<String, Double>>> {
            val i = index.coerceIn(0, ordered.size)
            val a = ordered.getOrNull(i - 1)?.second
            val b = ordered.getOrNull(i)?.second
            if (a != null && b != null && abs(b - a) < MIN_GAP) {
                val renumber = ordered.mapIndexed { k, (id, pos) -> id to (if (k < i) k else k + 1).toDouble() to pos }
                    .filter { (np, pos) -> np.second != pos }.map { it.first }
                return i.toDouble() to renumber
            }
            return when {
                a == null && b == null -> 0.0
                b == null -> a!! + 1
                a == null -> b - 1
                else -> (a + b) / 2
            } to emptyList()
        }
    }
}

/**
 * Quick capture into checklists (the app's own pages have their own buttons; the shell needs a target): an empty run
 * named after the title or the first line of the text.
 */
class ChecklistCaptureTarget : dev.welles.notes.core.data.CaptureTarget {
    override val key = "checklists"
    override val displayName = "Checkliste"
    override val entityType = RUN_TYPE

    override suspend fun createData(content: dev.welles.notes.core.model.CaptureContent, contextId: String) = jsonOf(
        "templateId" to null,
        "title" to ((content.title?.takeIf { it.isNotBlank() } ?: content.text.lineSequence().firstOrNull { it.isNotBlank() })?.trim()?.take(MAX_TITLE)?.takeIf { it.isNotEmpty() } ?: "Checkliste"),
        "icon" to null,
    )
}
