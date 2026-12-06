package dev.welles.notes.feature.shopping.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.feature.shopping.ShoppingCategories
import dev.welles.notes.feature.shopping.data.ItemEdit
import dev.welles.notes.feature.shopping.data.ShoppingItem
import dev.welles.notes.feature.shopping.data.ShoppingStore

/** Edit an entry: emoji, name, quantity, category, shop; delete; have the product's [icon] drawn anew. */
@Composable
fun ItemDialog(
    item: ShoppingItem,
    stores: List<ShoppingStore>,
    icon: String?,
    onRedrawIcon: () -> Unit,
    onSave: (ItemEdit) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Gone right away when a new one is asked for; the new icon replaces it once it arrives (also while open).
    var shownIcon by remember(icon) { mutableStateOf(icon) }
    var emoji by remember { mutableStateOf(item.emoji.orEmpty()) }
    var name by remember { mutableStateOf(item.name) }
    var quantity by remember { mutableStateOf(item.quantity.orEmpty()) }
    // null = "Keine". An unknown category from a newer version stays selected (and saved) unless another is picked.
    var category by remember { mutableStateOf(item.category?.takeIf { it != ShoppingCategories.NONE }) }
    val knownStore = item.storeId?.takeIf { id -> stores.any { it.id == id } }
    var store by remember { mutableStateOf(knownStore) }

    fun save() {
        // "Keine" is remembered as a choice (nothing fills it in later); still undecided stays undecided.
        val chosen = category ?: if (item.category == null) null else ShoppingCategories.NONE
        // A shop deleted meanwhile stays as it is unless another one is picked.
        val shop = store ?: if (knownStore == null) item.storeId else null
        onSave(ItemEdit(name, quantity, chosen, emoji, shop))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = ::save, enabled = name.isNotBlank()) { Text("Speichern") } },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ToolButton(Icons.Outlined.Delete, "Löschen", onDelete)
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                shownIcon?.let { svg ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProductSymbol(svg, null, 56.dp)
                        TextButton(onClick = { shownIcon = null; onRedrawIcon() }) { Text("Icon neu zeichnen") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Too long is refused rather than cut: cutting could split an emoji sequence.
                    OutlinedTextField(emoji, { if (it.length <= 32) emoji = it }, Modifier.width(88.dp), label = { Text("Emoji") }, singleLine = true)
                    OutlinedTextField(
                        name, { name = it.take(120) }, Modifier.weight(1f), label = { Text("Name") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    )
                }
                OutlinedTextField(quantity, { quantity = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("Menge") }, singleLine = true)
                Picker(
                    label = "Kategorie",
                    selected = category,
                    options = listOf<Pair<String?, String>>(null to "Keine") + ShoppingCategories.all,
                    // An unknown category is listed without a heading, so it reads as "Keine" here too (and is kept on save).
                    display = { key -> ShoppingCategories.known(key)?.let(ShoppingCategories::label) ?: "Keine" },
                    onSelect = { category = it },
                )
                Picker(
                    label = "Laden",
                    selected = store,
                    options = listOf<Pair<String?, String>>(null to "Egal") + stores.map { it.id to it.name },
                    display = { id -> stores.firstOrNull { it.id == id }?.name ?: "Egal" },
                    onSelect = { store = it },
                )
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Picker(label: String, selected: String?, options: List<Pair<String?, String>>, display: (String?) -> String, onSelect: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(
            value = display(selected),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((key, text) in options) DropdownMenuItem(text = { Text(text) }, onClick = { onSelect(key); open = false })
        }
    }
}
