package dev.welles.notes.tasks.reminders

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.welles.notes.core.ui.Navigator
import dev.welles.notes.core.ui.SettingsSection
import dev.welles.notes.core.ui.SettingsStatus
import dev.welles.notes.feature.tasks.TaskReminder
import dev.welles.notes.feature.tasks.TaskReminders
import dev.welles.notes.feature.tasks.data.TaskDao
import dev.welles.notes.feature.tasks.data.toModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalTime
import org.koin.core.context.GlobalContext

/** "Erinnerungen" in the settings: the morning summary (on/off, time) and what Android allows. */
class RemindersSection(private val reminders: Reminders) : SettingsSection {
    override val order = 30
    override val key = "reminders"
    override val title = "Erinnerungen"
    override val icon = Icons.Outlined.Notifications

    @Composable
    override fun status(): SettingsStatus {
        val context = LocalContext.current
        val morning by remember { reminders.observeMorning() }.collectAsState(null)
        var allowed by remember { mutableStateOf(ReminderPermissions.notifications(context)) }
        LifecycleResumeEffect(Unit) { allowed = ReminderPermissions.notifications(context); onPauseOrDispose {} }
        if (!allowed) return SettingsStatus("Benachrichtigungen sind aus", alert = true)
        val time = morningTime(morning)
        return SettingsStatus(time?.let { "Morgens um ${TaskReminders.formatTime(it)}" } ?: "Morgens aus")
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content(navigator: Navigator) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val stored by remember { reminders.observeMorning() }.collectAsState(null)
        val morning = morningTime(stored)
        var picking by remember { mutableStateOf(false) }
        // Read again when coming back from the system settings.
        var refresh by remember { mutableIntStateOf(0) }
        // Back from the system settings: a permission given there takes effect (geofences, the alarm) right away.
        LifecycleResumeEffect(Unit) { refresh++; scope.launch { runCatching { reminders.check() }.onFailure { Log.w("Reminders", "Check failed", it) } }; onPauseOrDispose {} }
        val notify = remember(refresh) { ReminderPermissions.notifications(context) }
        val exact = remember(refresh) { ReminderPermissions.exactAlarms(context) }
        val precise = remember(refresh) { ReminderPermissions.preciseLocation(context) }
        val background = remember(refresh) { ReminderPermissions.backgroundLocation(context) }
        // Denied without a dialog (asked twice before, or switched off in the system): the system page instead.
        val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) openSystemSettings(context, notifications = true)
            refresh++; scope.launch { runCatching { reminders.check() }.onFailure { Log.w("Reminders", "Check failed", it) } }
        }
        val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) openSystemSettings(context, notifications = false)
            refresh++; scope.launch { runCatching { reminders.check() }.onFailure { Log.w("Reminders", "Check failed", it) } }
        }

        // Fine together with coarse (Android ignores fine alone), then on to "always".
        val askPreciseHere = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
            if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true) askLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            else openSystemSettings(context, notifications = false)
            refresh++
        }

        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(Icons.Outlined.WbSunny, null)
                Column(Modifier.weight(1f)) {
                    Text("Morgens erinnern", style = MaterialTheme.typography.titleMedium)
                    Text("Eine Meldung mit allen Aufgaben, die heute fällig sind", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(morning != null, { on -> scope.launch { reminders.setMorning(if (on) Reminders.DEFAULT_MORNING else null) } })
            }
            if (morning != null) OutlinedButton(onClick = { picking = true }, modifier = Modifier.padding(start = 40.dp)) {
                Text("Um ${TaskReminders.formatTime(morning)}")
            }
            Text("Erinnert wird nur auf diesem Gerät.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Permission(Icons.Outlined.Notifications, "Benachrichtigungen", if (notify) "Erlaubt" else "Nicht erlaubt: es kommen keine Erinnerungen", notify) {
                if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                else openSystemSettings(context, notifications = true)
            }
            Permission(Icons.Outlined.Alarm, "Pünktlich", if (exact) "Erinnerungen kommen auf die Minute" else "Nicht erlaubt: Erinnerungen können sich verspäten", exact) {
                context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            Permission(
                Icons.Outlined.LocationOn, "Standort für Orte",
                when {
                    background -> "Immer erlaubt: Erinnerungen beim Ankommen und Verlassen"
                    precise -> "Nur während der Nutzung: Orte erinnern nicht"
                    else -> "Nicht erlaubt: Orte erinnern nicht"
                },
                background,
            ) {
                // Android asks for "always" only after the precise location; the second step opens the system page.
                if (!precise) askPreciseHere.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                else askLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }

        if (picking && morning != null) {
            val state = rememberTimePickerState(morning.hour, morning.minute, is24Hour = true)
            AlertDialog(
                onDismissRequest = { picking = false },
                title = { Text("Morgens um") },
                text = { TimePicker(state) },
                confirmButton = { TextButton(onClick = { picking = false; scope.launch { reminders.setMorning(LocalTime(state.hour, state.minute)) } }) { Text("OK") } },
                dismissButton = { TextButton(onClick = { picking = false }) { Text("Abbrechen") } },
            )
        }
    }

    @Composable
    private fun Permission(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String, ok: Boolean, fix: () -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(icon, null)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(text, style = MaterialTheme.typography.bodySmall, color = if (ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
            }
            if (!ok) TextButton(onClick = { runCatching(fix).onFailure { Log.w("Reminders", "Settings not opened", it) } }) { Text("Erlauben") }
        }
    }

    private fun morningTime(stored: String?): LocalTime? = when (stored) {
        null -> Reminders.DEFAULT_MORNING
        "off" -> null
        else -> TaskReminders.parseTime(stored) ?: Reminders.DEFAULT_MORNING
    }
}

/**
 * Asks for what reminders need once, when they are first used: notifications as soon as a task has a reminder (or the
 * morning summary would show one), the location "always" when a task reminds of a place. Later only in the settings.
 */
@Composable
fun ReminderPermissionPrompts() {
    val context = LocalContext.current
    val koin = GlobalContext.getOrNull() ?: return
    val dao = koin.getOrNull<TaskDao>() ?: return
    val prefs = remember { context.getSharedPreferences("reminders", Context.MODE_PRIVATE) }
    val kinds by remember {
        // The morning summary needs notifications only while it is on (it shows tasks with a day).
        val morningOn = koin.getOrNull<Reminders>()?.observeMorning()?.map { it != "off" } ?: kotlinx.coroutines.flow.flowOf(false)
        combine(dao.observeAllOpen(), morningOn) { list, morning ->
            val reminders = list.flatMap { it.toModel().reminders }
            (reminders.isNotEmpty() || (morning && list.any { it.dueDate != null })) to reminders.any { it is TaskReminder.Place }
        }
    }.collectAsState(false to false)
    val (wantsNotifications, wantsLocation) = kinds
    var explainLocation by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // A permission given now takes effect right away (geofences are only registered with it).
    val recheck = { scope.launch { runCatching { koin.getOrNull<Reminders>()?.check() } }; Unit }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { recheck() }
    val askBackground = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { recheck() }
    // Fine together with coarse: Android ignores a request for fine alone. "Always" only after fine.
    val askPrecise = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true) askBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) else recheck()
    }

    LaunchedEffect(wantsNotifications) {
        if (!wantsNotifications || prefs.getBoolean(ASKED_NOTIFY, false) || ReminderPermissions.notifications(context)) return@LaunchedEffect
        prefs.edit().putBoolean(ASKED_NOTIFY, true).apply()
        askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    LaunchedEffect(wantsLocation) {
        if (!wantsLocation || prefs.getBoolean(ASKED_LOCATION, false) || ReminderPermissions.backgroundLocation(context)) return@LaunchedEffect
        prefs.edit().putBoolean(ASKED_LOCATION, true).apply()
        explainLocation = true
    }
    if (explainLocation) AlertDialog(
        onDismissRequest = { explainLocation = false },
        title = { Text("Erinnerungen an Orten") },
        text = { Text("Damit Aufgaben beim Ankommen oder Verlassen eines Orts erinnern kann, braucht die App den genauen Standort und „Immer erlauben“. Er bleibt auf dem Gerät.") },
        confirmButton = {
            TextButton(onClick = {
                explainLocation = false
                if (ReminderPermissions.preciseLocation(context)) askBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                else askPrecise.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }) { Text("Erlauben") }
        },
        dismissButton = { TextButton(onClick = { explainLocation = false }) { Text("Später") } },
    )
}

private const val ASKED_NOTIFY = "asked-notifications"
private const val ASKED_LOCATION = "asked-location"

/** The app's notification settings, or its page in the system settings (permissions). */
private fun openSystemSettings(context: Context, notifications: Boolean) {
    val intent = if (notifications) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { Log.w("Reminders", "Settings not opened", it) }
}
