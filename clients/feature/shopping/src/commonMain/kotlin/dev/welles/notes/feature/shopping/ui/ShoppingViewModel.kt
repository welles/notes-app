package dev.welles.notes.feature.shopping.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ShoppingUiState(
    val loading: Boolean = true,
    val stores: List<ShoppingStore> = emptyList(),
    /** Selected shop; null = all. */
    val store: String? = null,
    /** Waiting items of the view, grouped by category (null = none first, then the supermarket order). */
    val groups: List<Pair<String?, List<ShoppingItem>>> = emptyList(),
    /** Checked items of the view, latest first. */
    val inCart: List<ShoppingItem> = emptyList(),
    val suggestions: List<ShoppingProduct> = emptyList(),
) {
    /** A deleted or unknown shop counts as "any shop". */
    fun storeOf(item: ShoppingItem): ShoppingStore? = item.storeId?.let { id -> stores.firstOrNull { it.id == id } }
    val empty: Boolean get() = groups.isEmpty() && inCart.isEmpty()
}

class ShoppingViewModel(private val repository: ShoppingRepository) : ViewModel() {
    private val selected = MutableStateFlow<String?>(null)
    private val query = MutableStateFlow("")
    private val adding = Mutex()

    val state: StateFlow<ShoppingUiState> = combine(repository.items, repository.stores, repository.products, selected, query) { items, stores, products, sel, q ->
        val store = sel?.takeIf { s -> stores.any { it.id == s } }
        fun storeOf(i: ShoppingItem) = i.storeId?.takeIf { id -> stores.any { it.id == id } }
        // In a shop's view: its items plus those for any shop.
        val visible = items.filter { store == null || storeOf(it) == null || storeOf(it) == store }
        ShoppingUiState(
            loading = false,
            stores = stores,
            store = store,
            groups = visible.filter { !it.checked }
                .groupBy { dev.welles.notes.feature.shopping.ShoppingCategories.known(it.category) }
                .toList()
                .sortedBy { (key, _) -> dev.welles.notes.feature.shopping.ShoppingCategories.order(key) },
            inCart = visible.filter { it.checked }.sortedByDescending { it.checkedAt },
            suggestions = ShoppingRepository.suggestions(q, items, products),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ShoppingUiState())

    fun selectStore(id: String?) {
        selected.value = id
    }

    fun onQuery(text: String) {
        query.value = text
    }

    /**
     * A quick second add waits for the first instead of racing it. [onExisting] gets the message when the product is
     * already waiting on the list (with its shop if that view does not show it).
     */
    fun add(text: String, split: Boolean = true, onExisting: (String) -> Unit = {}) = viewModelScope.launch {
        if (text.isBlank()) return@launch
        val view = state.value
        val result = adding.withLock { repository.add(text, view.store, split) } ?: return@launch
        if (!result.existed) return@launch
        val shop = repository.item(result.id)?.let(view::storeOf)
        onExisting(if (view.store != null && shop != null && shop.id != view.store) "Steht schon drauf · ${shop.name}" else "Steht schon drauf")
    }

    fun setChecked(item: ShoppingItem, checked: Boolean) = viewModelScope.launch { repository.setChecked(item.id, checked) }
    fun update(item: ShoppingItem, edit: ItemEdit) = viewModelScope.launch { repository.update(item.id, edit) }
    fun delete(item: ShoppingItem, onDone: () -> Unit = {}) = viewModelScope.launch { repository.delete(item.id); onDone() }
    fun restore(id: String) = viewModelScope.launch { repository.restore(id) }
    fun complete(onDone: (Int) -> Unit) = viewModelScope.launch { onDone(repository.complete()) }
}
