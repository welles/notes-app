package dev.welles.notes.tasks.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.glance.appwidget.updateAll
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.todayIn

/**
 * Redraws the widgets when the day turns ("Heute" and the day labels), also without any change to the tasks: an alarm
 * shortly after midnight (inexact, needs no permission), and a changed clock or time zone.
 */
class NewDayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                runCatching { TasksWidget().updateAll(context) }
                schedule(context)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** (Re)sets the alarm for the next midnight in the device's time zone; called whenever a widget is drawn. */
        fun schedule(context: Context) {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            val zone = TimeZone.currentSystemDefault()
            val next = Clock.System.todayIn(zone).plus(DatePeriod(days = 1)).atStartOfDayIn(zone).toEpochMilliseconds()
            val intent = PendingIntent.getBroadcast(
                context, 0, Intent(context, NewDayReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            // Within ten minutes after midnight; the system may batch it with other alarms.
            runCatching { alarms.setWindow(AlarmManager.RTC, next, 10 * 60 * 1000L, intent) }
        }
    }
}
