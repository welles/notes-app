package dev.welles.notes.tasks.reminders

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.util.Log
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.feature.tasks.ReminderPlanner
import dev.welles.notes.feature.tasks.TaskDates
import dev.welles.notes.feature.tasks.TaskReminder
import dev.welles.notes.feature.tasks.TaskReminders
import dev.welles.notes.feature.tasks.data.Place
import dev.welles.notes.feature.tasks.data.PlaceDao
import dev.welles.notes.feature.tasks.data.Task
import dev.welles.notes.feature.tasks.data.TaskDao
import dev.welles.notes.feature.tasks.data.toModel
import dev.welles.notes.feature.tasks.ui.descriptionPreview
import dev.welles.notes.tasks.MainActivity
import dev.welles.notes.tasks.R
import kotlin.coroutines.resume
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

private const val TAG = "Reminders"

/**
 * Notifications for reminders, on this device only (docs/task-reminders.md). Everything goes through [check]: it shows
 * what came due since the last check (time reminders, "Später", the morning summary), takes back notifications of tasks
 * that are done or gone, sets one exact alarm for the next check and keeps the geofences of the places in step. It is
 * called by that alarm, after a reboot or a change of the clock, and whenever tasks, places, settings or the active
 * context change. Only tasks of the device's active context remind (a private phone on "Privat" shows nothing of
 * "Arbeit"); the others are planned all the same and count as shown, so switching contexts does not bring up a day of
 * missed reminders. Unread notifications a switch takes back are kept and come again with their context.
 */
class Reminders(
    private val context: Context,
    private val tasks: TaskDao,
    private val places: PlaceDao,
    private val settings: LocalSettingsDao,
    private val contexts: ContextRepository,
    private val clock: Clock = Clock.System,
) {
    private val lock = Mutex()
    private val notifier = ReminderNotifier(context)
    private val dates = TaskDates(clock)

    /** The time of the morning summary, null = off (default 8:00). */
    suspend fun morning(): LocalTime? = when (val v = settings.get(KEY_MORNING)) {
        null -> DEFAULT_MORNING
        OFF -> null
        else -> TaskReminders.parseTime(v) ?: DEFAULT_MORNING
    }

    suspend fun setMorning(time: LocalTime?) =
        settings.put(LocalSetting(KEY_MORNING, time?.let(TaskReminders::formatTime) ?: OFF))

    fun observeMorning() = settings.observe(KEY_MORNING)

    suspend fun check() = lock.withLock {
        val zone = TimeZone.currentSystemDefault()
        val now = now(zone)
        val open = tasks.listAllOpen().map { it.toModel() }
        // Bookkeeping in plain preferences, not the settings table: the watcher observes that, a write there would start the next check.
        val prefs = prefs()
        val snoozes = prefs.all.mapNotNull { (k, v) -> if (k.startsWith(SNOOZE)) (v as? String)?.let(TaskReminders::parseAt)?.let { k.removePrefix(SNOOZE) to it } else null }.toMap()
        val shown = prefs.getStringSet(KEY_SHOWN, null)
        val last = prefs.getString(KEY_LAST, null)?.let(TaskReminders::parseAt)
        // The very first check (no bookkeeping yet) takes everything past as shown.
        val active = contexts.activeIdOrDefault()
        val plan = ReminderPlanner.plan(open, shown?.toSet() ?: if (last == null) null else emptySet(), last, now, morning(), snoozes, zone, active)
        val placeList = places.all().map { it.toModel() }
        val mine = open.filter { it.contextId == active }
        val nowMs = clock.now().toEpochMilliseconds()
        val edit = prefs.edit()

        // Notifications of another context (after switching) are taken back but kept: they come again, unread, once
        // their context is active again (a tap on another context's widget must not lose them).
        // Shown again quietly, with their first time: nothing new came.
        val parked = prefs.all.mapNotNull { (k, v) -> if (k.startsWith(PARKED)) (v as? String)?.let(::unpark)?.let { k.removePrefix(PARKED) to it } else null }.toMap()
        for ((id, p) in parked) {
            val task = open.firstOrNull { it.id == id }
            when {
                task == null || nowMs - p.atMs >= ReminderPlanner.CATCH_UP.inWholeMilliseconds || movedOn(p.day, task.dueDate, now.date) -> edit.remove(PARKED + id)
                // Kept while it cannot be shown (notifications off): the day limit clears it.
                task.contextId == active -> if (notifier.task(task, p.text, postedAt = p.postedMs)) edit.remove(PARKED + id)
            }
        }
        // After the old ones: a task taken back again now keeps its new entry.
        for (p in notifier.keepOnly(open.associate { it.id to it.dueDate }, mine.mapTo(HashSet()) { it.id }, now.date)) {
            edit.putString(PARKED + p.taskId, "$nowMs|${p.postedMs}|${p.day.orEmpty()}|${p.text}")
        }
        for (due in plan.due) {
            notifier.task(due.task, text(due.task, due.reminder, placeList))
            edit.remove(PARKED + due.task.id)
        }
        showMorning(plan.morning, open, now.date, active, prefs, edit)
        // Nothing synced yet (a new install before its first pull): the first real check, with the tasks, is the one
        // that takes everything past as shown.
        if (last != null || open.isNotEmpty()) edit.putString(KEY_LAST, TaskReminders.formatAt(now)).putStringSet(KEY_SHOWN, plan.shown)
        // Shown (or the task is gone): "Später" is used up. One of another context waits for it.
        for (id in plan.snoozesUsed) edit.remove(SNOOZE + id)
        // Arrivals older than the hour they block.
        for ((k, v) in prefs.all) if (k.startsWith(PLACE) && nowMs - ((v as? Long) ?: 0) >= 1.hours.inWholeMilliseconds) edit.remove(k)
        edit.apply()

        schedule(plan.next?.toInstant(zone)?.toEpochMilliseconds())
        runCatching { geofences(mine, placeList) }.onFailure { Log.w(TAG, "Geofences not updated", it) }
    }

    /** "Später": shown again in an hour (on this device). */
    suspend fun snooze(taskId: String) {
        val zone = TimeZone.currentSystemDefault()
        val later = (clock.now() + 1.hours).toLocalDateTime(zone)
        prefs().edit().putString(SNOOZE + taskId, TaskReminders.formatAt(LocalDateTime(later.date, LocalTime(later.hour, later.minute)))).apply()
        notifier.cancel(taskId)
        check()
    }

    /** Arrived at or left places ([placeIds], from a geofence): their open tasks, at most once an hour each. */
    suspend fun arrived(placeIds: Set<String>, on: String) = lock.withLock {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val nowMs = clock.now().toEpochMilliseconds()
        val placeList = places.all().map { it.toModel() }
        val active = contexts.activeIdOrDefault()
        for (task in tasks.listAllOpen().map { it.toModel() }) {
            if (task.contextId != active) continue
            val r = task.reminders.filterIsInstance<TaskReminder.Place>().firstOrNull { it.placeId in placeIds && it.on == on } ?: continue
            val key = "$PLACE${task.id}.${r.placeId}.$on"
            if (nowMs - prefs.getLong(key, 0) < 1.hours.inWholeMilliseconds) continue
            prefs.edit().putLong(key, nowMs).remove(PARKED + task.id).apply()
            notifier.task(task, text(task, r, placeList))
        }
    }

    /** After a reboot the geofences are gone: registered anew with the next check. */
    fun forgetGeofences() = prefs().edit().remove(KEY_FENCES).apply()

    private class Parked(val atMs: Long, val postedMs: Long, val day: String?, val text: String)

    private fun unpark(value: String): Parked? {
        val parts = value.split('|', limit = 4)
        if (parts.size < 4) return null
        return Parked(parts[0].toLongOrNull() ?: return null, parts[1].toLongOrNull() ?: return null, parts[2].ifEmpty { null }, parts[3])
    }

    /**
     * The morning summary, per context: [due] (the morning time came) shows it for the active context. A switch takes
     * back the summary of the old context; the new one gets its own (quietly) if it has not had one today, and the old
     * one comes again when its context is active again. One swiped away stays away.
     */
    private suspend fun showMorning(due: Boolean, open: List<Task>, today: LocalDate, active: String, prefs: SharedPreferences, edit: SharedPreferences.Editor) {
        val day = today.toString()
        val had = if (prefs.getString(KEY_MORNING_DAY, null) == day) prefs.getStringSet(KEY_MORNING_CONTEXTS, null).orEmpty().toMutableSet() else mutableSetOf()
        had -= notifier.keepMorning(active)
        when {
            due -> {
                notifier.morning(ReminderPlanner.morningTasks(open, today, active), dates, active, silent = false)
                edit.putString(KEY_MORNING_DAY, day)
                had.clear()
                had += active
            }
            prefs.getString(KEY_MORNING_DAY, null) == day && active !in had && morning() != null -> {
                notifier.morning(ReminderPlanner.morningTasks(open, today, active), dates, active, silent = true)
                had += active
            }
        }
        edit.putStringSet(KEY_MORNING_CONTEXTS, had)
    }

    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun now(zone: TimeZone) = clock.now().toLocalDateTime(zone).let { LocalDateTime(it.date, LocalTime(it.hour, it.minute)) }

    private fun text(task: Task, reminder: TaskReminder?, places: List<Place>): String {
        val why = when (reminder) {
            is TaskReminder.Place -> TaskReminders.label(reminder, dates.today) { id -> places.firstOrNull { it.id == id }?.name }
            null -> "Später"
            else -> task.dueDate?.let { "Fällig: ${dates.label(it)}" }
        }
        return listOfNotNull(why, descriptionPreview(task.description)).joinToString(" · ").ifEmpty { "Erinnerung" }
    }

    private fun schedule(atMillis: Long?) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = ReminderReceiver.alarm(context)
        if (atMillis == null) {
            alarms.cancel(intent)
            return
        }
        // Exact: a reminder at 15:00 should come at 15:00. USE_EXACT_ALARM is granted to this app (not from the Play Store).
        runCatching {
            if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, intent)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, intent)
        }.onFailure { Log.w(TAG, "Alarm not set", it) }
    }

    /**
     * Geofences for the places that open tasks remind of (set ones only), registered anew only when they changed. Needs
     * the precise location "always"; without it there are none.
     */
    @SuppressLint("MissingPermission") // checked in allowed()
    private suspend fun geofences(open: List<Task>, places: List<Place>) {
        val wanted = places.filter { p -> p.isSet && open.any { t -> t.reminders.any { it is TaskReminder.Place && it.placeId == p.id } } }
        val allowed = ReminderPermissions.backgroundLocation(context)
        val signature = if (allowed) wanted.joinToString(";") { "${it.id},${it.latitude},${it.longitude},${it.radiusOrDefault}" } else ""
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_FENCES, null) == signature) return
        val client = LocationServices.getGeofencingClient(context)
        val intent = GeofenceReceiver.intent(context)
        await { client.removeGeofences(intent).addOnCompleteListener { _ -> it() } }
        if (signature.isNotEmpty()) {
            val request = GeofencingRequest.Builder()
                // Only real changes: registering anew must not report the place one is at.
                .setInitialTrigger(0)
                .addGeofences(wanted.take(MAX_FENCES).map { p ->
                    Geofence.Builder()
                        .setRequestId(p.id)
                        .setCircularRegion(p.latitude!!, p.longitude!!, p.radiusOrDefault.toFloat())
                        .setExpirationDuration(Geofence.NEVER_EXPIRE)
                        .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
                        .build()
                })
                .build()
            var ok = false
            await { done -> client.addGeofences(request, intent).addOnSuccessListener { ok = true }.addOnCompleteListener { done() } }
            if (!ok) return // e.g. location off: tried again with the next check
        }
        prefs.edit().putString(KEY_FENCES, signature).apply()
    }

    private suspend fun await(start: (() -> Unit) -> Unit) {
        withTimeoutOrNull(20_000) { suspendCancellableCoroutine { c -> start { if (c.isActive) c.resume(Unit) } } }
    }

    companion object {
        val DEFAULT_MORNING = LocalTime(8, 0)
        private const val OFF = "off"
        const val KEY_MORNING = "reminders.morning"
        private const val KEY_LAST = "lastCheck"
        private const val SNOOZE = "snooze."
        private const val KEY_SHOWN = "shown"
        private const val PLACE = "place."
        /** A notification taken back by a switch of the context: `parkedAtMillis|postedAtMillis|day|text`, kept for [ReminderPlanner.CATCH_UP]. */
        private const val PARKED = "parked."
        /** The day the morning summary came, and the contexts that have had theirs that day. */
        private const val KEY_MORNING_DAY = "morningDay"
        private const val KEY_MORNING_CONTEXTS = "morningContexts"
        private const val PREFS = "reminders"
        private const val KEY_FENCES = "fences"
        /** Android allows 100 per app. */
        private const val MAX_FENCES = 100
    }
}

/** Notifications: one per task (tag = its id), and the morning summary. */
class ReminderNotifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Erinnerungen", NotificationManager.IMPORTANCE_HIGH))
        manager.createNotificationChannel(NotificationChannel(CHANNEL_MORNING, "Morgens", NotificationManager.IMPORTANCE_DEFAULT))
    }

    /** [postedAt]: shown again after a switch of the context, quietly and with the time it first came. False: not shown (notifications off). */
    fun task(task: Task, text: String, postedAt: Long? = null): Boolean {
        if (!ReminderPermissions.notifications(context)) return false
        val day = task.dueDate?.toString()
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(task.title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .apply { if (postedAt != null) setWhen(postedAt).setShowWhen(true).quiet() }
            .setContentIntent(open(task.id))
            .addAction(Notification.Action.Builder(null, "Erledigt", ReminderActionReceiver.intent(context, ReminderActionReceiver.DONE, task.id, day)).build())
            .addAction(Notification.Action.Builder(null, "Später", ReminderActionReceiver.intent(context, ReminderActionReceiver.SNOOZE, task.id, day)).build())
            // The day it was shown for: once the task moved on (ticked elsewhere), the notification goes.
            .addExtras(android.os.Bundle().apply { putString(EXTRA_DAY, day) })
            .build()
        manager.notify(task.id, ID_TASK, n)
        return true
    }

    fun morning(tasks: List<Task>, dates: TaskDates, contextId: String, silent: Boolean) {
        if (tasks.isEmpty() || !ReminderPermissions.notifications(context)) return
        val title = if (tasks.size == 1) "Heute: 1 Aufgabe" else "Heute: ${tasks.size} Aufgaben"
        val style = Notification.InboxStyle()
        tasks.take(MORNING_LINES).forEach { style.addLine((it.priority?.let { p -> "P$p  " } ?: "") + it.title) }
        if (tasks.size > MORNING_LINES) style.setSummaryText("und ${tasks.size - MORNING_LINES} weitere")
        val n = Notification.Builder(context, CHANNEL_MORNING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(tasks.joinToString(", ") { it.title })
            .setStyle(style)
            .setAutoCancel(true)
            .apply { if (silent) quiet() }
            .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            // Its context: after switching to another, it goes.
            .addExtras(android.os.Bundle().apply { putString(EXTRA_CONTEXT, contextId) })
            .build()
        manager.notify(TAG_MORNING, ID_MORNING, n)
    }

    fun cancel(taskId: String) = manager.cancel(taskId, ID_TASK)

    /** A notification taken back because its task is in another context than the active one, to show again later. */
    data class Parked(val taskId: String, val postedMs: Long, val day: String?, val text: String)

    /**
     * Takes back notifications of tasks that are done or gone, or whose day moved on since (also when that happened on
     * another device), and those of open tasks outside [active] (another context): returned, to show again.
     */
    fun keepOnly(open: Map<String, LocalDate?>, active: Set<String>, today: LocalDate): List<Parked> {
        val parked = mutableListOf<Parked>()
        for (n in runCatching { manager.activeNotifications }.getOrDefault(emptyArray())) {
            if (n.id != ID_TASK || n.tag == null) continue
            val day = n.notification.extras.getString(EXTRA_DAY)
            if (n.tag !in open || movedOn(day, open[n.tag], today)) manager.cancel(n.tag, ID_TASK)
            else if (n.tag !in active) {
                n.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.let { parked += Parked(n.tag, n.notification.`when`, day, it.toString()) }
                manager.cancel(n.tag, ID_TASK)
            }
        }
        return parked
    }

    /** Takes back the morning summary of another context than [activeContext] (after switching). */
    fun keepMorning(activeContext: String): Set<String> {
        val gone = mutableSetOf<String>()
        for (n in runCatching { manager.activeNotifications }.getOrDefault(emptyArray())) {
            // Without a context (posted by an older version): kept.
            val of = n.notification.extras.getString(EXTRA_CONTEXT) ?: continue
            if (n.id == ID_MORNING && of != activeContext) { manager.cancel(n.tag, ID_MORNING); gone += of }
        }
        return gone
    }

    private fun open(taskId: String) = PendingIntent.getActivity(
        context, taskId.hashCode(),
        Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_TASK, taskId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val CHANNEL = "reminders"
        const val CHANNEL_MORNING = "reminders-morning"
        private const val ID_TASK = 1
        private const val ID_MORNING = 2
        private const val TAG_MORNING = "morning"
        private const val MORNING_LINES = 6
        private const val EXTRA_DAY = "dev.welles.notes.tasks.DAY"
        private const val EXTRA_CONTEXT = "dev.welles.notes.tasks.CONTEXT"
    }
}

object ReminderPermissions {
    fun notifications(context: Context) =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    fun preciseLocation(context: Context) =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun backgroundLocation(context: Context) = preciseLocation(context) &&
        context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun exactAlarms(context: Context) = context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
}

/**
 * The task is on another occurrence than the one a notification was shown for ([shown], `yyyy-MM-dd`): ticked elsewhere,
 * a recurring one moved to a later day. The server moving an overdue task to yesterday overnight does not count.
 */
fun movedOn(shown: String?, current: LocalDate?, today: LocalDate): Boolean {
    val before = TaskDates.parse(shown)
    if (before == current) return false
    return !(before != null && current != null && before <= today && current <= today)
}

/**
 * Shown without sound or heads-up (the framework has no `setSilent`): a member of a group alerts only through its
 * summary, and this group has none. As `NotificationCompat.setSilent` does it.
 */
private fun Notification.Builder.quiet(): Notification.Builder =
    setGroup("dev.welles.notes.tasks.QUIET").setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
