package dev.welles.notes.core.sync

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CapabilitiesTest {
    private val settled = SyncUiState(settled = true)

    @Test
    fun not_assumed_before_the_stored_state_is_read() =
        assertFalse(SyncUiState().assumes("ai"))

    @Test
    fun assumed_while_never_synced() =
        assertTrue(settled.assumes("ai"))

    @Test
    fun not_assumed_without_a_server() =
        assertFalse(settled.copy(status = SyncStatus.NotConfigured).assumes("ai"))

    @Test
    fun known_capabilities_decide() {
        val known = settled.copy(capabilities = setOf("sync.v1", "ai"))
        assertTrue(known.assumes("ai"))
        assertFalse(known.assumes("shopping.icons"))
        assertTrue(known.aiAssumed)
    }
}
