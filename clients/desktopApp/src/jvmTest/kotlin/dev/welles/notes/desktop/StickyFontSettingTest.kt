package dev.welles.notes.desktop

import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.ui.installedFontFamilies
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withTimeout

class StickyFontSettingTest {
    private class MemorySettings : LocalSettingsDao {
        val values = MutableStateFlow(emptyMap<String, String>())
        override suspend fun get(key: String) = values.value[key]
        override fun observe(key: String): Flow<String?> = values.map { it[key] }
        override suspend fun put(setting: LocalSetting) { values.value += setting.key to setting.value }
        override suspend fun remove(key: String) { values.value -= key }
        override suspend fun withPrefix(prefix: String) = values.value.filterKeys { it.startsWith(prefix) }.map { LocalSetting(it.key, it.value) }
    }

    @Test
    fun stored_trimmed_and_reset_to_default(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val dao = MemorySettings()
            val setting = StickyFontSetting(dao, scope, initial = null)
            assertNull(setting.name.value)
            assertNull(setting.family.value)

            setting.set("  Keine Schrift 4711 ")
            assertEquals("Keine Schrift 4711", dao.values.value[StickyFontSetting.KEY])
            withTimeout(5000) { setting.name.first { it == "Keine Schrift 4711" } }
            // Not installed: the default font.
            assertNull(setting.family.value)

            installedFontFamilies().firstOrNull()?.let { installed ->
                setting.set(installed)
                withTimeout(5000) { setting.family.first { it != null } }
            }

            setting.set("   ")
            assertNull(dao.values.value[StickyFontSetting.KEY])
            withTimeout(5000) { setting.name.first { it == null } }
            withTimeout(5000) { setting.family.first { it == null } }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun initial_value_is_there_before_the_database_answers() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val name = installedFontFamilies().firstOrNull() ?: return
            val setting = StickyFontSetting(MemorySettings().apply { values.value = mapOf(StickyFontSetting.KEY to name) }, scope, initial = name)
            assertEquals(name, setting.name.value)
            assertNotNull(setting.family.value)
        } finally {
            scope.cancel()
        }
    }
}
