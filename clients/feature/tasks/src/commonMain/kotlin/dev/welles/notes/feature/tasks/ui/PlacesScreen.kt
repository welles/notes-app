package dev.welles.notes.feature.tasks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.WrongLocation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.SectionLabel
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.feature.tasks.FoundPlace
import dev.welles.notes.feature.tasks.Located
import dev.welles.notes.feature.tasks.PlaceLocator
import dev.welles.notes.feature.tasks.data.Place
import dev.welles.notes.feature.tasks.data.PlaceRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

const val ROUTE_PLACES = "tasks/places"

class PlacesViewModel(private val repository: PlaceRepository) : ViewModel() {
    val places = repository.all().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun create(name: String, then: (String) -> Unit = {}) = viewModelScope.launch { repository.create(name)?.let(then) }
    fun rename(id: String, name: String) = viewModelScope.launch { repository.rename(id, name) }
    fun setRadius(id: String, radius: Int) = viewModelScope.launch { repository.setRadius(id, radius) }
    fun setLocation(id: String, found: FoundPlace?) = viewModelScope.launch { repository.setLocation(id, found?.latitude, found?.longitude, found?.address) }
    fun delete(id: String) = viewModelScope.launch { repository.delete(id) }
}

/** Places for reminders: tap one to name it, set where it is (Android) and its radius; "Zuhause" and "Arbeit" as suggestions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlacesScreen(vm: PlacesViewModel = koinViewModel()) {
    val places by vm.places.collectAsStateCompat()
    val locator = getKoin().getOrNull<PlaceLocator>()
    var editing by remember { mutableStateOf<String?>(null) }
    var newName by remember { mutableStateOf("") }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 640.dp).fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "title") {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SectionLabel("Orte")
                    Text(
                        "Für Erinnerungen beim Ankommen oder Verlassen." + if (locator == null) " Festgelegt werden Orte am Handy oder im Web." else "",
                        style = MaterialTheme.typography.bodySmall, color = muted,
                    )
                }
            }
            items(places.orEmpty(), key = { it.id }) { p ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClickLabel = "${p.name} bearbeiten", role = Role.Button) { editing = p.id }
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(
                        if (p.isSet) Icons.Filled.Place else Icons.Outlined.WrongLocation, null,
                        tint = if (p.isSet) MaterialTheme.colorScheme.primary else muted,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.bodyLarge)
                        Text(where(p), style = MaterialTheme.typography.bodySmall, color = muted)
                    }
                    Text(radiusLabel(p.radiusOrDefault), style = MaterialTheme.typography.labelMedium, color = muted)
                }
            }
            item(key = "new") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val missing = Place.SUGGESTIONS.filter { s -> places.orEmpty().none { it.name.equals(s, ignoreCase = true) } }
                    if (missing.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (s in missing) AssistChip(
                            onClick = { vm.create(s) { editing = it } },
                            label = { Text(s) },
                            leadingIcon = { Icon(Icons.Outlined.Add, null, Modifier.size(18.dp)) },
                        )
                    }
                    fun add() {
                        if (newName.isBlank()) return
                        vm.create(newName) { editing = it }
                        newName = ""
                    }
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it.replace('\n', ' ').take(Place.MAX_NAME) },
                        placeholder = { Text("Neuer Ort") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { add() }),
                        trailingIcon = { ToolButton(Icons.Outlined.Add, "Anlegen", { add() }, enabled = newName.isNotBlank()) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    places?.firstOrNull { it.id == editing }?.let { p -> PlaceDialog(p, locator, vm, onClose = { editing = null }) }
}

private fun where(p: Place): String = when {
    p.address != null && p.isSet -> p.address
    p.isSet -> "${coordinate(p.latitude!!)}, ${coordinate(p.longitude!!)}"
    else -> "Noch nicht festgelegt"
}

private fun coordinate(v: Double): String {
    val scaled = kotlin.math.round(v * 100_000).toLong()
    val sign = if (scaled < 0) "-" else ""
    val abs = kotlin.math.abs(scaled)
    return "$sign${abs / 100_000}.${(abs % 100_000).toString().padStart(5, '0')}"
}

private fun radiusLabel(r: Int) = if (r >= 1000) "${r / 1000}${if (r % 1000 != 0) ",${(r % 1000) / 100}" else ""} km" else "$r m"

/** Name, where it is (current location or an address, where a [locator] is), radius, delete. Changes are saved at once. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaceDialog(place: Place, locator: PlaceLocator?, vm: PlacesViewModel, onClose: () -> Unit) {
    val snackbar = LocalSnackbar.current
    val scope = LocalAppScope.current ?: rememberCoroutineScope()
    val local = rememberCoroutineScope()
    var name by remember(place.id) { mutableStateOf(place.name) }
    var query by remember(place.id) { mutableStateOf("") }
    var results by remember(place.id) { mutableStateOf<List<FoundPlace>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val locate = locator?.rememberLocate()
    val repository = koinInject<PlaceRepository>()

    fun close() {
        if (name.isNotBlank() && name.trim() != place.name) vm.rename(place.id, name)
        onClose()
    }

    AlertDialog(
        onDismissRequest = ::close,
        title = { Text(place.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.replace('\n', ' ').take(Place.MAX_NAME) },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(where(place), style = MaterialTheme.typography.bodyMedium)
                if (locator != null && locate != null) {
                    OutlinedButton(onClick = {
                        busy = true; message = null
                        local.launch {
                            val here = locate()
                            busy = false
                            when (here) {
                                is Located.Found -> vm.setLocation(place.id, here.place)
                                is Located.Imprecise -> message = here.accuracy?.let { "Zu ungenau (±${it.toInt()} m). Draußen oder mit WLAN erneut versuchen." }
                                    ?: "Dafür braucht die App den genauen Standort (in den Berechtigungen „Genau“ wählen)."
                                Located.Unavailable -> message = "Standort nicht verfügbar (Berechtigung, Standort an?)"
                            }
                        }
                    }, enabled = !busy) {
                        Icon(Icons.Outlined.MyLocation, null, Modifier.size(18.dp).padding(end = 0.dp))
                        Text("  Aktuellen Standort übernehmen")
                    }
                    fun search() {
                        if (query.isBlank()) return
                        busy = true; message = null
                        local.launch {
                            val found = locator.search(query.trim())
                            busy = false
                            results = found
                            if (found.isEmpty()) message = "Nichts gefunden"
                        }
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it.replace('\n', ' ') },
                        label = { Text("Adresse suchen") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search() }),
                        trailingIcon = { ToolButton(Icons.Outlined.Search, "Suchen", { search() }, enabled = query.isNotBlank() && !busy) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    results?.forEach { r ->
                        Text(
                            r.address ?: "${coordinate(r.latitude)}, ${coordinate(r.longitude)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable(role = Role.Button) {
                                vm.setLocation(place.id, r); results = null; query = ""
                            }.padding(vertical = 8.dp),
                        )
                    }
                }
                if (busy) CircularProgressIndicator(Modifier.size(24.dp))
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                SectionLabel("Radius")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val radii = (Place.RADII + place.radiusOrDefault).distinct().sorted()
                    for (r in radii) FilterChip(selected = place.radiusOrDefault == r, onClick = { vm.setRadius(place.id, r) }, label = { Text(radiusLabel(r)) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (place.isSet) ToolButton(Icons.Outlined.LocationOff, "Standort entfernen", { vm.setLocation(place.id, null) })
                    ToolButton(Icons.Outlined.Delete, "Löschen", {
                        vm.delete(place.id)
                        onClose()
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            val r = snackbar.showSnackbar("${place.name} gelöscht", "Rückgängig", duration = SnackbarDuration.Short)
                            // On the app's scope: the screen (and its view model) may be gone by then.
                            if (r == SnackbarResult.ActionPerformed) repository.restore(place.id)
                        }
                    })
                }
            }
        },
        confirmButton = { TextButton(onClick = ::close) { Text("Fertig") } },
    )
}
