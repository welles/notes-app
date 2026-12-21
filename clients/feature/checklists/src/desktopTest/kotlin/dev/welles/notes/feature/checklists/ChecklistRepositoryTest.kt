package dev.welles.notes.feature.checklists

import dev.welles.notes.core.model.NotesJson
import dev.welles.notes.feature.checklists.data.ChecklistRepository
import dev.welles.notes.feature.checklists.data.ChecklistStates
import dev.welles.notes.feature.checklists.data.ChecklistsContextKind
import dev.welles.notes.feature.checklists.data.Group
import dev.welles.notes.feature.checklists.data.Item
import dev.welles.notes.feature.checklists.data.Parent
import dev.welles.notes.feature.checklists.data.RUN_TYPE
import dev.welles.notes.feature.checklists.data.RunTree
import dev.welles.notes.feature.checklists.data.TemplateTree
import dev.welles.notes.feature.checklists.data.Tick
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject

class ChecklistRepositoryTest {
    private val db = testChecklistsDatabase()
    private val store = db.store()
    private val repo = ChecklistRepository(db.templateDao(), db.runDao(), db.sectionDao(), db.itemDao(), db.iconDao(), store)
    private val home = ChecklistsContextKind.defaultId

    @AfterTest
    fun close() = db.close()

    private suspend fun template(id: String): TemplateTree = repo.templateTree(id).first()!!
    private suspend fun run(id: String): RunTree = repo.runTree(id).first()!!
    private fun titles(g: Group) = g.items.map { it.title }
    private fun RunTree.item(title: String): Item = groups.flatMap { it.items }.single { it.title == title }

    /** "Packliste": "Pass" without a section, then "Bad" (Zahnbürste, Duschgel) and "Kleidung" (T-Shirt). */
    private suspend fun packingList(): Triple<String, String, String> {
        val t = repo.createTemplate(home, "Packliste")
        val p = Parent.template(t)
        val bad = repo.addSection(p, "Bad")!!
        val kleidung = repo.addSection(p, "Kleidung")!!
        repo.addItem(p, null, "Pass")
        repo.addItem(p, bad, "Zahnbürste")
        repo.addItem(p, bad, "Duschgel")
        repo.addItem(p, kleidung, "3× T-Shirt")
        return Triple(t, bad, kleidung)
    }

    @Test
    fun a_run_is_a_linked_copy_that_later_template_changes_do_not_reach() = runTest {
        val (t, bad, _) = packingList()
        val r = repo.startRun(t, "Mallorca")!!
        repo.addItem(Parent.template(t), bad, "Sonnencreme")

        val tree = run(r)
        assertEquals(listOf(listOf("Pass"), listOf("Zahnbürste", "Duschgel"), listOf("3× T-Shirt")), tree.groups.map(::titles))
        assertEquals(template(t).groups[1].section!!.id, tree.groups[1].section!!.templateSectionId)
        assertTrue(tree.groups.flatMap { it.items }.all { tree.counterpartOf(it) != null })
        val overview = repo.overview(home).first()
        assertEquals(listOf(Triple(r, 0, 4)), overview.runs.map { Triple(it.run.id, it.checked, it.total) })
        assertEquals(listOf("Packliste"), overview.templates.map { it.title })
    }

    @Test
    fun points_are_done_skipped_or_open_and_ticks_can_be_undone() = runTest {
        val (t, _, _) = packingList()
        val r = repo.startRun(t, "Reise")!!
        val pass = run(r).item("Pass")

        val before = repo.setState(pass.id, ChecklistStates.DONE)!!
        assertEquals(Tick(pass.id, null, null), before)
        assertNull(repo.setState(pass.id, ChecklistStates.DONE)) // unchanged
        repo.setState(pass.id, ChecklistStates.SKIPPED)
        assertEquals(ChecklistStates.SKIPPED to 1, run(r).item("Pass").state to run(r).checked)

        repo.undo(listOf(before))
        assertNull(run(r).item("Pass").state)

        val ticks = repo.skipOpen(r, run(r).groups[1].section!!.id)
        assertEquals(2, ticks.size)
        assertEquals(listOf(ChecklistStates.SKIPPED, ChecklistStates.SKIPPED), run(r).groups[1].items.map { it.state })
        repo.undo(ticks)
        assertEquals(0, run(r).checked)
    }

    @Test
    fun a_point_added_with_also_in_template_goes_after_its_predecessor() = runTest {
        val (t, bad, _) = packingList()
        val r = repo.startRun(t, "Reise")!!
        val runBad = run(r).groups[1].section!!.id
        repo.addItem(Parent.template(t), bad, "Kamm") // the template grew meanwhile

        repo.addItem(Parent.run(r), runBad, "Sonnencreme", alsoInTemplate = true)
        repo.addItem(Parent.run(r), runBad, "Nur diesmal")

        assertEquals(listOf("Zahnbürste", "Duschgel", "Sonnencreme", "Kamm"), titles(template(t).groups[1]))
        val tree = run(r)
        assertNotNull(tree.counterpartOf(tree.item("Sonnencreme")))
        assertNull(tree.counterpartOf(tree.item("Nur diesmal")))
    }

    @Test
    fun sections_added_or_adopted_in_a_run_are_made_in_the_template() = runTest {
        val (t, _, _) = packingList()
        val r = repo.startRun(t, "Reise")!!
        val strand = repo.addSection(Parent.run(r), "Strand", alsoInTemplate = true)!!
        repo.addItem(Parent.run(r), strand, "Handtuch", alsoInTemplate = true)
        val technik = repo.addSection(Parent.run(r), "Technik")!!
        val kabel = repo.addItem(Parent.run(r), technik, "Ladekabel")!!
        assertTrue(repo.adopt(kabel))
        assertFalse(repo.adopt(kabel))

        val tt = template(t)
        assertEquals(listOf(null, "Bad", "Kleidung", "Strand", "Technik"), tt.groups.map { it.section?.title })
        assertEquals(listOf("Handtuch"), titles(tt.groups[3]))
        assertEquals(listOf("Ladekabel"), titles(tt.groups[4]))
        assertEquals(tt.groups[4].section!!.id, run(r).groups[4].section!!.templateSectionId)
    }

    @Test
    fun a_point_changes_or_leaves_its_counterpart() = runTest {
        val (t, _, _) = packingList()
        val r = repo.startRun(t, "Reise")!!
        val shirt = run(r).item("3× T-Shirt")
        repo.updateItem(shirt.id, "5× T-Shirt", "die bunten")
        assertTrue(run(r).differsFromTemplate(run(r).item("5× T-Shirt")))

        assertTrue(repo.updateInTemplate(shirt.id))
        assertEquals("5× T-Shirt" to "die bunten", template(t).groups[2].items.single().let { it.title to it.note })
        assertFalse(run(r).differsFromTemplate(run(r).item("5× T-Shirt")))

        assertTrue(repo.removeFromTemplate(shirt.id))
        assertTrue(template(t).groups[2].items.isEmpty())
        assertNull(run(r).counterpartOf(run(r).item("5× T-Shirt")))
    }

    @Test
    fun an_empty_run_saved_as_template_is_linked_to_it() = runTest {
        val r = repo.createEmptyRun(home, "Umzug")
        val kueche = repo.addSection(Parent.run(r), "Küche", alsoInTemplate = true)!! // no template: only the run
        repo.addItem(Parent.run(r), kueche, "Kühlschrank abtauen")
        repo.addItem(Parent.run(r), null, "Nachsendeauftrag")
        repo.setState(run(r).item("Nachsendeauftrag").id, ChecklistStates.DONE)

        val t = repo.saveAsTemplate(r, "Umzug")!!
        assertEquals(listOf(listOf("Nachsendeauftrag"), listOf("Kühlschrank abtauen")), template(t).groups.map(::titles))
        assertTrue(template(t).groups.flatMap { it.items }.all { it.state == null })
        val tree = run(r)
        assertEquals(t, tree.template?.id)
        assertTrue(tree.groups.flatMap { it.items }.all { tree.counterpartOf(it) != null })
    }

    @Test
    fun closing_a_run_deletes_it_and_deleting_the_template_keeps_runs() = runTest {
        val (t, _, _) = packingList()
        val r = repo.startRun(t, "Reise")!!
        repo.deleteTemplate(t)
        assertNull(run(r).template)
        assertNull(repo.startRun(t, "Noch eine"))

        repo.closeRun(r)
        assertNull(repo.runTree(r).first())
        assertTrue(repo.overview(home).first().runs.isEmpty())
        val pushed = NotesJson.decodeFromString(JsonObject.serializer(), db.outboxDao().all().single { it.entityType == RUN_TYPE }.payload)
        assertNotNull(pushed["deletedAt"])
    }

    @Test
    fun sections_and_templates_move_and_a_point_of_a_gone_section_shows_first() = runTest {
        val (t, bad, kleidung) = packingList()
        repo.moveSectionBy(kleidung, -1)
        assertEquals(listOf(null, "Kleidung", "Bad"), template(t).groups.map { it.section?.title })
        repo.moveSectionBy(bad, 1) // already last
        repo.deleteSection(bad)
        assertEquals(listOf(null, "Kleidung"), template(t).groups.map { it.section?.title })
        assertFalse(template(t).groups.flatMap { it.items }.any { it.title == "Zahnbürste" })

        val a = repo.createTemplate(home, "A")
        repo.moveTemplateBy(a, -1)
        assertEquals(listOf("A", "Packliste"), repo.overview(home).first().templates.map { it.title })
        assertEquals(1.0 to 0.0, ChecklistRepository.insert(listOf("x" to 0.0), 1).first to ChecklistRepository.insert(listOf("x" to 1.0), 0).first)
    }
}

class ChecklistChangesTest {
    private val db = testChecklistsDatabase()
    private val store = db.store()
    private val repo = ChecklistRepository(db.templateDao(), db.runDao(), db.sectionDao(), db.itemDao(), db.iconDao(), store)
    private val home = ChecklistsContextKind.defaultId

    @AfterTest
    fun close() = db.close()

    /** What a widget shows changed: [changes] gives a new value (the widget refreshes on it). */
    @Test
    fun every_change_a_widget_shows_changes_the_marker() = runTest {
        val r = repo.createEmptyRun(home, "Reise")
        val bad = repo.addSection(Parent.run(r), "Bad")!!
        val pass = repo.addItem(Parent.run(r), null, "Pass")!!
        var last = repo.changes().first()
        suspend fun changed(what: String) {
            val now = repo.changes().first()
            kotlin.test.assertNotEquals(last, now, what)
            last = now
        }

        repo.setState(pass, ChecklistStates.DONE); changed("tick")
        repo.setState(pass, ChecklistStates.SKIPPED); changed("done → nicht zutreffend (count unchanged)")
        repo.updateItem(pass, "Reisepass", null); changed("rename a point")
        repo.renameSection(bad, "Badezimmer"); changed("rename a section")
        repo.deleteSection(bad); changed("delete an empty section")
        store.applyRemote(
            dev.welles.notes.core.model.SyncEnvelope(
                dev.welles.notes.feature.checklists.data.ICON_TYPE, dev.welles.notes.feature.checklists.data.ChecklistText.iconId("Reisepass"), 5, false,
                dev.welles.notes.core.data.jsonOf(
                    "id" to dev.welles.notes.feature.checklists.data.ChecklistText.iconId("Reisepass"), "createdAt" to "2026-12-21T09:00:00.000Z",
                    "modifiedAt" to "2026-12-21T09:00:00.000Z", "deletedAt" to null, "version" to 5, "text" to "Reisepass", "icon" to "<svg/>",
                ),
            ),
        ); changed("an icon arrives")

        assertNotNull(repo.item(pass))
        repo.deleteItem(pass); changed("delete a point")
        assertNull(repo.item(pass))
    }
}
