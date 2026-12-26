package dev.welles.notes.ideas.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.glance.appwidget.GlanceAppWidgetManager
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Shuffles the "Ideenliste" anew when the day turns, also without a sync: an alarm shortly after midnight (inexact,
 * needs no permission), and a changed clock or time zone.
 */
class NewDayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                IdeaListWidget.updateAll(context)
                // No widget placed (any more): no daily wake-up either; placing one schedules it again.
                if (runCatching { GlanceAppWidgetManager(context).getGlanceIds(IdeaListWidget::class.java) }.getOrNull().isNullOrEmpty()) cancel(context)
                else schedule(context)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** (Re)sets the alarm for the next midnight in the device's time zone; called whenever a widget session starts. */
        fun schedule(context: Context) {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            val next = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            // Within ten minutes after midnight; the system may batch it with other alarms.
            runCatching { alarms.setWindow(AlarmManager.RTC, next, 10 * 60 * 1000L, intent(context)) }
        }

        private fun cancel(context: Context) {
            runCatching { context.getSystemService(AlarmManager::class.java)?.cancel(intent(context)) }
        }

        private fun intent(context: Context) = PendingIntent.getBroadcast(
            context, 0, Intent(context, NewDayReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
