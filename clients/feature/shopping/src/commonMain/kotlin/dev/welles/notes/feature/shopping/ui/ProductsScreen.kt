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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.welles.notes.core.ui.EmptyState
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.feature.shopping.ShoppingCategories
import dev.welles.notes.feature.shopping.ShoppingText
import dev.welles.notes.feature.shopping.data.ShoppingProduct
import dev.welles.notes.feature.shopping.data.ShoppingRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/** [onList]: ids of the products with an entry on the list; only theirs does the server draw icons for. */
data class ProductsUiState(
    val loading: Boolean = true,
    val query: String = "",
    val products: List<ShoppingProduct> = emptyList(),
    val onList: Set<String> = emptySet(),
)

class ProductsViewModel(private val repository: ShoppingRepository) : ViewModel() {
    private val query = MutableStateFlow("")

    /** All products by name; with a query those whose name contains it. */
    val state: StateFlow<ProductsUiState> = combine(repository.products, repository.items, query) { products, items, q ->
        val wanted = ShoppingText.normalize(q)
        ProductsUiState(
            loading = false,
            query = q,
            products = products.asSequence()
                .filter { !it.deleted }
                .map { it to ShoppingText.normalize(it.name) }
                .filter { (_, name) -> wanted.isEmpty() || wanted in name }
                .sortedBy { it.second }
                .map { it.first }
                .toList(),
            onList = items.mapTo(HashSet()) { ShoppingText.productId(it.name) },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProductsUiState())

    fun onQuery(text: String) {
        query.value = text
    }

    fun update(product: ShoppingProduct, name: String, category: String?) = viewModelScope.launch { repository.updateProduct(product, name, category) }
    fun redrawIcon(product: ShoppingProduct) = viewModelScope.launch { repository.clearIcon(product.name) }
    fun delete(product: ShoppingProduct, onDone: () -> Unit) = viewModelScope.launch { repository.deleteProduct(product.id); onDone() }
    fun restore(id: String) = viewModelScope.launch { repository.restoreProduct(id) }
}

/** Everything the list has learned: search, change name and category, have the icon drawn anew, delete. */
@Composable
fun ProductsScreen(vm: ProductsViewModel = koinViewModel()) {
    val state by vm.state.collectAsStateCompat()
    val snackbar = LocalSnackbar.current
    val scope = LocalAppScope.current ?: rememberCoroutineScope()
    var editing by remember { mutableStateOf<ShoppingProduct?>(null) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            item(key = "search") {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = vm::onQuery,
                    placeholder = { Text("Suchen") },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (!state.loading && state.products.isEmpty()) item(key = "empty") {
                EmptyState(Icons.Outlined.Search, "Keine Produkte", Modifier.fillParentMaxHeight(0.6f), scrollable = false)
            }
            items(state.products, key = { it.id }) { p ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClickLabel = "${p.name} bearbeiten", role = Role.Button) { editing = p }
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ProductSymbol(p.icon, 24.dp, drawing = p.id in state.onList)
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        ShoppingCategories.known(p.category)?.let {
                            Text(ShoppingCategories.label(it), style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1)
                        }
                    }
                    if (p.purchaseCount > 0) Text("${p.purchaseCount}×", style = MaterialTheme.typography.bodyMedium, color = muted)
                }
            }
        }
    }

    editing?.let { product ->
        // The current state of the product (an icon may arrive while the dialog is open).
        val current = state.products.firstOrNull { it.id == product.id } ?: product
        ProductDialog(
            // What the user changes is judged against the state the dialog opened with; only the icon is live.
            product = product,
            icon = current.icon,
            drawing = current.id in state.onList,
            onRedrawIcon = { vm.redrawIcon(current) },
            onSave = { name, category -> editing = null; vm.update(product, name, category) },
            onDelete = {
                editing = null
                vm.delete(current) {
                    scope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        val result = snackbar.showSnackbar("${current.name} gelöscht", actionLabel = "Rückgängig", duration = SnackbarDuration.Short)
                        if (result == SnackbarResult.ActionPerformed) vm.restore(current.id)
                    }
                }
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun ProductDialog(
    product: ShoppingProduct,
    icon: String?,
    drawing: Boolean,
    onRedrawIcon: () -> Unit,
    onSave: (name: String, category: String?) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(product.name) }
    // null = "Keine"; see ItemDialog.
    var category by remember { mutableStateOf(product.category?.takeIf { it != ShoppingCategories.NONE }) }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = { onSave(name, category ?: if (product.category == null) null else ShoppingCategories.NONE) },
                enabled = name.isNotBlank(),
            ) { Text("Speichern") }
        },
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
                CategoryPicker(category) { category = it }
            }
        },
    )
}
