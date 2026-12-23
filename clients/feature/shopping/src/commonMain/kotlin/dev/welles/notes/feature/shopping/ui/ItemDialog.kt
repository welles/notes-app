package dev.welles.notes.feature.shopping.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.feature.shopping.QuantityInput
import dev.welles.notes.feature.shopping.ShoppingCategories
import dev.welles.notes.feature.shopping.data.ItemEdit
import dev.welles.notes.feature.shopping.data.ShoppingItem
import dev.welles.notes.feature.shopping.data.ShoppingStore

/**
 * Edit an entry: name, quantity, category, shop; delete; have the product's [icon] drawn anew. [drawing]: the entry is
 * still on the list, so the server draws its product's icon (see [ProductSymbol]).
 */
@Composable
fun ItemDialog(
    item: ShoppingItem,
    stores: List<ShoppingStore>,
    icon: String?,
    drawing: Boolean,
    onRedrawIcon: () -> Unit,
    onSave: (ItemEdit) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(item.name) }
    var quantity by remember { mutableStateOf(QuantityInput.of(item.quantity)) }
    // null = "Keine". An unknown category from a newer version stays selected (and saved) unless another is picked.
    var category by remember { mutableStateOf(item.category?.takeIf { it != ShoppingCategories.NONE }) }
    val knownStore = item.storeId?.takeIf { id -> stores.any { it.id == id } }
    var store by remember { mutableStateOf(knownStore) }

    fun save() {
        // "Keine" is remembered as a choice (nothing fills it in later); still undecided stays undecided.
        val chosen = category ?: if (item.category == null) null else ShoppingCategories.NONE
        // A shop deleted meanwhile stays as it is unless another one is picked.
        val shop = store ?: if (knownStore == null) item.storeId else null
        onSave(ItemEdit(name, quantity.text, chosen, shop))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = ::save, enabled = name.isNotBlank() && quantity.valid) { Text("Speichern") } },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ToolButton(Icons.Outlined.Delete, "Löschen", onDelete)
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DialogIcon(icon, drawing, onRedrawIcon)
                OutlinedTextField(
                    name, { name = it.take(120) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                QuantityFields(quantity) { quantity = it }
                CategoryPicker(category) { category = it }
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

/** How much to buy: a number (− and +) and a free unit; both may stay empty. */
@Composable
private fun QuantityFields(value: QuantityInput, onChange: (QuantityInput) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = value.number,
            onValueChange = { onChange(value.withNumber(it)) },
            label = { Text("Menge") },
            singleLine = true,
            isError = !value.valid,
            textStyle = LocalTextStyle.current.copy(textAlign = TextAlign.Center),
            leadingIcon = { IconButton(onClick = { onChange(value.less()) }, enabled = value.canLess) { Icon(Icons.Filled.Remove, "Eins weniger") } },
            trailingIcon = { IconButton(onClick = { onChange(value.more()) }, enabled = value.canMore) { Icon(Icons.Filled.Add, "Eins mehr") } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
            modifier = Modifier.weight(1.6f),
        )
        OutlinedTextField(
            value = value.unit,
            onValueChange = { onChange(value.withUnit(it)) },
            label = { Text("Einheit") },
            placeholder = { Text("Stück") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            modifier = Modifier.weight(1f),
        )
    }
}

/** null = "Keine". An unknown category is listed without a heading, so it reads as "Keine" here too (and is kept on save). */
@Composable
internal fun CategoryPicker(selected: String?, onSelect: (String?) -> Unit) = Picker(
    label = "Kategorie",
    selected = selected,
    options = listOf<Pair<String?, String>>(null to "Keine") + ShoppingCategories.all,
    display = { key -> ShoppingCategories.known(key)?.let(ShoppingCategories::label) ?: "Keine" },
    onSelect = onSelect,
)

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

/**
 * The product's icon at the top of its dialog, with "Icon neu zeichnen". Asked for a new one, it gives way to a
 * placeholder right away, which the new icon replaces once it arrives (also while the dialog is open). Without an icon
 * and none being drawn ([drawing]: see [ProductSymbol]), nothing.
 */
@Composable
internal fun DialogIcon(icon: String?, drawing: Boolean, onRedraw: () -> Unit) {
    var shown by remember(icon) { mutableStateOf(icon) }
    if (shown == null && !(drawing && serverDrawsIcons())) return
    Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ProductSymbol(shown, 56.dp, drawing)
        if (shown != null) TextButton(onClick = { shown = null; onRedraw() }) { Text("Icon neu zeichnen") }
        else Text("Wird gezeichnet …", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
