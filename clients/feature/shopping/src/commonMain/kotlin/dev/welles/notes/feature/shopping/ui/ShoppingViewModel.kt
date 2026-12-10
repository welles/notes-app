package dev.welles.notes.feature.shopping.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.welles.notes.feature.shopping.ShoppingList
import dev.welles.notes.feature.shopping.data.CheckOffs
import dev.welles.notes.feature.shopping.data.ItemEdit
import dev.welles.notes.feature.shopping.data.ShoppingItem
import dev.welles.notes.feature.shopping.data.ShoppingProduct
import dev.welles.notes.feature.shopping.data.ShoppingRepository
import dev.welles.notes.feature.shopping.data.ShoppingStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ShoppingUiState(
    val loading: Boolean = true,
    val stores: List<ShoppingStore> = emptyList(),
    /** Selected shop; null = all. */
    val store: String? = null,
    /** Waiting items of the view (and those just checked here), grouped by category (null = none first, then the supermarket order). */
    val groups: List<Pair<String?, List<ShoppingItem>>> = emptyList(),
    val suggestions: List<ShoppingProduct> = emptyList(),
    /** Icon of each item's product, by item id (items without one are missing). */
    val icons: Map<String, String> = emptyMap(),
    /** Ids of all entries on the list (any shop, also those not shown). */
    val listed: Set<String> = emptySet(),
) {
    fun iconOf(item: ShoppingItem): String? = icons[item.id]

    /** A deleted or unknown shop counts as "any shop". */
    fun storeOf(item: ShoppingItem): ShoppingStore? = item.storeId?.let { id -> stores.firstOrNull { it.id == id } }
    val empty: Boolean get() = groups.isEmpty()
}

class ShoppingViewModel(private val repository: ShoppingRepository, private val checkOffs: CheckOffs) : ViewModel() {
    private val selected = MutableStateFlow<String?>(null)
    private val query = MutableStateFlow("")
    private val view = combine(selected, query, checkOffs.lingering) { sel, q, lingering -> Triple(sel, q, lingering) }

    val state: StateFlow<ShoppingUiState> = combine(repository.items, repository.stores, repository.products, view) { items, stores, products, (sel, q, lingering) ->
        val store = ShoppingList.selected(sel, stores)
        val visible = ShoppingList.visible(items, stores, store)
        ShoppingUiState(
            loading = false,
            stores = stores,
            store = store,
            groups = ShoppingList.groups(visible, lingering),
            suggestions = ShoppingRepository.suggestions(q, items, products),
            icons = ShoppingList.icons(items, products),
            listed = items.mapTo(HashSet()) { it.id },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ShoppingUiState())

    fun selectStore(id: String?) {
        selected.value = id
    }

    fun onQuery(text: String) {
        query.value = text
    }

    /**
     * [onExisting] gets the message when the product is already waiting on the list (with its shop if that view does
     * not show it).
     */
    fun add(text: String, split: Boolean = true, onExisting: (String) -> Unit = {}) = viewModelScope.launch {
        if (text.isBlank()) return@launch
        val view = state.value
        val result = repository.add(text, view.store, split) ?: return@launch
        if (!result.existed) return@launch
        val shop = repository.item(result.id)?.let(view::storeOf)
        onExisting(if (view.store != null && shop != null && shop.id != view.store) "Steht schon drauf · ${shop.name}" else "Steht schon drauf")
    }

    /** Check off, or take the check back while it is still shown. */
    fun toggle(item: ShoppingItem) = checkOffs.tap(item.id)
    fun update(item: ShoppingItem, edit: ItemEdit) = viewModelScope.launch { repository.update(item, edit) }
    fun delete(item: ShoppingItem, onDone: () -> Unit = {}) = viewModelScope.launch { repository.delete(item.id); onDone() }
    fun restore(id: String) = viewModelScope.launch { repository.restore(id) }
    fun redrawIcon(item: ShoppingItem) = viewModelScope.launch { repository.clearIcon(item.name) }
}
