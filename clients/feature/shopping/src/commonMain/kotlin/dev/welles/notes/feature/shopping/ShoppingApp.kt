package dev.welles.notes.feature.shopping

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import dev.welles.notes.core.data.LocalEntityHandler
import dev.welles.notes.core.ui.FormColumn
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.NavStack
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.core.ui.ROUTE_SETTINGS
import dev.welles.notes.core.ui.SettingsRow
import dev.welles.notes.core.ui.SettingsSection
import dev.welles.notes.core.ui.StartupErrorScreen
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.TopBarAction
import dev.welles.notes.core.ui.settingsRoute
import dev.welles.notes.feature.shopping.data.CheckOffs
import dev.welles.notes.feature.shopping.data.ShoppingItemHandler
import dev.welles.notes.feature.shopping.data.ShoppingProductHandler
import dev.welles.notes.feature.shopping.data.ShoppingRepository
import dev.welles.notes.feature.shopping.data.ShoppingStoreHandler
import dev.welles.notes.feature.shopping.ui.ProductsScreen
import dev.welles.notes.feature.shopping.ui.ProductsViewModel
import dev.welles.notes.feature.shopping.ui.ShoppingScreen
import dev.welles.notes.feature.shopping.ui.ShoppingViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.koin.compose.getKoin
import dev.welles.notes.core.data.TrashSource
import dev.welles.notes.core.data.str
import dev.welles.notes.feature.shopping.data.ITEM_TYPE
import dev.welles.notes.feature.shopping.data.PRODUCT_TYPE
import dev.welles.notes.feature.shopping.data.STORE_TYPE
import dev.welles.notes.feature.shopping.data.ShoppingItemDao
import org.koin.core.qualifier.named
import androidx.compose.material.icons.outlined.Delete
import dev.welles.notes.core.ui.ROUTE_TRASH
import dev.welles.notes.core.ui.TrashScreen
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.bind
import org.koin.dsl.module

/**
 * Everything the shopping module registers. Needs the three shopping DAOs from the app's database.
 * The shopping list has no contexts: the app uses `storeModule`, not `coreModule`.
 */
val shoppingModule = module {
    single { ShoppingItemHandler(get()) } bind LocalEntityHandler::class
    single { ShoppingProductHandler(get()) } bind LocalEntityHandler::class
    single { ShoppingStoreHandler(get()) } bind LocalEntityHandler::class
    single(named("trash:$ITEM_TYPE")) { shoppingItemTrash(get()) }
    single(named("trash:$PRODUCT_TYPE")) { TrashSource(PRODUCT_TYPE, "Produkt", { it.str("name") ?: "" }) }
    single(named("trash:$STORE_TYPE")) { TrashSource(STORE_TYPE, "Laden", { it.str("name") ?: "" }) }
    single { ShoppingRepository(get(), get(), get(), get()) }
    single { CheckOffs(get()) }
    viewModelOf(::ShoppingViewModel)
    viewModelOf(::ProductsViewModel)
}

/** The shopping app: the list and the settings (Verbindung, App). No contexts, no module bar. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun ShoppingApp(startupError: Throwable? = null, addRequests: Flow<Unit> = emptyFlow()) {
    NotesTheme {
        if (startupError != null) StartupErrorScreen(startupError, "Einkauf") else ShoppingShell(addRequests)
    }
}

/** [addRequests]: show the list with the input focused (the widget's "+"). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun ShoppingShell(addRequests: Flow<Unit>) {
    val koin = getKoin()
    val topBarActions = remember { koin.getAll<TopBarAction>() }
    val sections = remember { koin.getAll<SettingsSection>().sortedBy { it.order } }
    val nav = remember { NavStack(ROUTE_LIST) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // One-shot: set by a request, cleared by the screen once it focused the input (not again after Einstellungen).
    var focusInput by remember { mutableStateOf(false) }
    LaunchedEffect(addRequests) {
        addRequests.collect {
            nav.resetTo(ROUTE_LIST)
            focusInput = true
        }
    }

    BackHandler(enabled = nav.canGoBack) { nav.back() }
    val path = nav.current
    val section = sections.firstOrNull { settingsRoute(it.key) == path }
    val title = when {
        path == ROUTE_SETTINGS -> "Einstellungen"
        path == ROUTE_PRODUCTS -> "Produkte"
        path == ROUTE_TRASH -> "Papierkorb"
        section != null -> section.title
        else -> "Einkauf"
    }

    CompositionLocalProvider(LocalSnackbar provides snackbar, LocalAppScope provides scope) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = { if (nav.canGoBack) ToolButton(Icons.AutoMirrored.Filled.ArrowBack, "Zurück", nav::back) },
                    title = { Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = {
                        topBarActions.forEach { it.Content(nav) }
                        if (path == ROUTE_LIST) {
                            ToolButton(Icons.AutoMirrored.Outlined.List, "Produkte", { nav.navigate(ROUTE_PRODUCTS) })
                            ToolButton(Icons.Outlined.Delete, "Papierkorb", { nav.navigate(ROUTE_TRASH) })
                            ToolButton(Icons.Outlined.Settings, "Einstellungen", { nav.navigate(ROUTE_SETTINGS) })
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                when {
                    path == ROUTE_LIST -> ShoppingScreen(focusInput = focusInput, onInputFocused = { focusInput = false })
                    path == ROUTE_PRODUCTS -> ProductsScreen()
                    path == ROUTE_TRASH -> TrashScreen()
                    path == ROUTE_SETTINGS -> FormColumn {
                        for (s in sections) {
                            val status = s.status()
                            SettingsRow(
                                s.icon, s.title, status?.text,
                                onClick = { s.action?.invoke() ?: nav.navigate(settingsRoute(s.key)) },
                                chevron = s.action == null,
                                statusColor = if (status?.alert == true) MaterialTheme.colorScheme.error else Color.Unspecified,
                            )
                        }
                    }
                    section != null -> section.Content(nav)
                    else -> LaunchedEffect(path) { nav.resetTo(ROUTE_LIST) }
                }
            }
        }
    }
}

private const val ROUTE_LIST = "shopping"
private const val ROUTE_PRODUCTS = "products"

/**
 * Shopping entries in the trash, as on the server: a checked entry that left the list was bought, not deleted; and
 * since the list holds a product once, an entry whose product is waiting again stays in the trash.
 */
fun shoppingItemTrash(items: ShoppingItemDao) = TrashSource(
    ITEM_TYPE, "Eintrag",
    title = { it.str("name") ?: "" },
    include = { it.str("checkedAt") == null },
    detail = { it.str("quantity") },
    blocked = { d ->
        val name = d.str("name") ?: ""
        val id = ShoppingText.productId(name)
        if (items.all().any { it.checkedAt == null && ShoppingText.productId(it.name) == id }) "$name steht schon auf der Liste" else null
    },
)
