package dev.welles.notes.feature.shopping.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.ui.ColorDot
import dev.welles.notes.core.ui.EmptyState
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.core.ui.SectionLabel
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.feature.shopping.ShoppingCategories
import dev.welles.notes.feature.shopping.data.ShoppingItem
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import dev.welles.notes.core.ui.serverHasAi
import dev.welles.notes.core.ui.pending

/**
 * The list: shop chips, the input with suggestions, waiting items by category.
 * [focusInput]: scroll to the input and focus it with the keyboard open, then report it with [onInputFocused].
 */
@Composable
fun ShoppingScreen(vm: ShoppingViewModel = koinViewModel(), focusInput: Boolean = false, onInputFocused: () -> Unit = {}) {
    val state by vm.state.collectAsStateCompat()
    val listState = rememberLazyListState()
    val inputFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(focusInput) {
        if (!focusInput) return@LaunchedEffect
        listState.scrollToItem(0)
        withFrameNanos { }
        runCatching { inputFocus.requestFocus() }
        keyboard?.show()
        onInputFocused()
    }
    val snackbar = LocalSnackbar.current
    val scope = LocalAppScope.current ?: androidx.compose.runtime.rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<ShoppingItem?>(null) }

    fun notify(message: String) = scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(message) }

    fun add(input: String, split: Boolean = true) = vm.add(input, split) { notify(it) }

    fun submit() {
        val input = text
        text = ""
        vm.onQuery("")
        add(input)
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxSize(), state = listState) {
            if (state.stores.isNotEmpty()) item(key = "stores") {
                LazyRow(
                    Modifier.fillMaxWidth().semantics { contentDescription = "Laden" },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item { FilterChip(selected = state.store == null, onClick = { vm.selectStore(null) }, label = { Text("Alle") }) }
                    items(state.stores, key = { it.id }) { s ->
                        FilterChip(
                            selected = state.store == s.id,
                            onClick = { vm.selectStore(s.id) },
                            label = { Text(s.name) },
                            leadingIcon = { ColorDot(NoteColors.accent(s.color)) },
                        )
                    }
                }
            }
            item(key = "input") {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; vm.onQuery(it) },
                    placeholder = { Text("Hinzufügen") },
                    singleLine = true,
                    trailingIcon = { ToolButton(Icons.Filled.Add, "Hinzufügen", ::submit) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(inputFocus),
                )
            }
            if (state.suggestions.isNotEmpty()) item(key = "suggestions") {
                val ai = serverHasAi()
                LazyRow(
                    Modifier.fillMaxWidth().semantics { contentDescription = "Vorschläge" },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.suggestions, key = { it.id }) { p ->
                        AssistChip(
                            onClick = { text = ""; vm.onQuery(""); add(p.name, split = false) },
                            label = { Text(p.name) },
                            // An icon still being drawn keeps its place, so the chip does not grow when it arrives.
                            leadingIcon = if (p.icon != null || ai) {
                                { ProductSymbol(p.icon, AssistChipDefaults.IconSize) }
                            } else null,
                        )
                    }
                }
            }
            if (!state.loading && state.empty) item(key = "empty") {
                EmptyState(Icons.Outlined.ShoppingCart, "Nichts zu kaufen", Modifier.fillParentMaxHeight(0.6f), scrollable = false)
            }
            for ((category, list) in state.groups) {
                if (category != null) item(key = "h-$category") {
                    SectionLabel(ShoppingCategories.label(category), Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp))
                }
                items(list, key = { it.id }) { item ->
                    ItemRow(item, state, onToggle = { vm.toggle(item) }, onOpen = { editing = item })
                }
            }
        }
    }

    editing?.let { item ->
        ItemDialog(
            item = item,
            stores = state.stores,
            icon = state.iconOf(item),
            onRedrawIcon = { vm.redrawIcon(item) },
            onSave = { edit -> editing = null; vm.update(item, edit) },
            onDelete = {
                editing = null
                vm.delete(item) {
                    scope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        val result = snackbar.showSnackbar("${item.name} gelöscht", actionLabel = "Rückgängig", duration = SnackbarDuration.Short)
                        if (result == SnackbarResult.ActionPerformed) vm.restore(item.id)
                    }
                }
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun ItemRow(item: ShoppingItem, state: ShoppingUiState, onToggle: () -> Unit, onOpen: () -> Unit) {
    // The shop is shown only in the "Alle" view.
    val store = if (state.store == null) state.storeOf(item) else null
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 4.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = item.checked,
            onCheckedChange = { onToggle() },
            // No section yet: the server's AI is still sorting it.
            modifier = Modifier.pending(item.category == null && !item.checked && serverHasAi())
                .semantics { contentDescription = "${item.name} im Wagen" },
        )
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClickLabel = "${item.name} bearbeiten", role = Role.Button, onClick = onOpen),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ProductSymbol(state.iconOf(item), 24.dp)
            Text(
                item.name,
                style = MaterialTheme.typography.bodyLarge,
                color = if (item.checked) muted else MaterialTheme.colorScheme.onSurface,
                textDecoration = if (item.checked) TextDecoration.LineThrough else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (item.quantity != null) Text(item.quantity, style = MaterialTheme.typography.bodyMedium, color = muted)
            if (store != null) Row(verticalAlignment = Alignment.CenterVertically) {
                ColorDot(NoteColors.accent(store.color))
                Text(store.name, style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(start = 4.dp))
            }
        }
    }
}
