package dev.welles.notes.feature.stickies.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import dev.welles.notes.core.model.NoteColorNames
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.core.ui.SectionLabel
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver

/**
 * The widget id this configuration activity was started for, or null if it is missing or does not belong to
 * [receiver] (the activities are exported, so any app could pass an arbitrary id).
 */
internal fun ComponentActivity.configuredWidgetId(receiver: Class<out GlanceAppWidgetReceiver>): Int? {
    val id = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        ?: AppWidgetManager.INVALID_APPWIDGET_ID
    if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return null
    val ids = runCatching { AppWidgetManager.getInstance(this).getAppWidgetIds(ComponentName(this, receiver)) }.getOrNull()
    return id.takeIf { ids?.contains(it) == true }
}

internal fun ComponentActivity.setWidgetResult(appWidgetId: Int, ok: Boolean) =
    setResult(if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))

/** Settings are already stored (the running widget session observes them); this only refreshes a widget without a session. */
internal suspend fun ComponentActivity.finishConfiguration(appWidgetId: Int, widget: GlanceAppWidget) {
    runCatching { widget.update(this, GlanceAppWidgetManager(this).getGlanceIdBy(appWidgetId)) }
    setWidgetResult(appWidgetId, ok = true)
    finish()
}

private fun WidgetBackground.label() = when (this) {
    WidgetBackground.Opaque -> "Deckend"
    WidgetBackground.TransparentLight -> "Helle Schrift"
    WidgetBackground.TransparentDark -> "Dunkle Schrift"
}

/** Background option shared by the widget configuration screens: three small previews of the widget. */
@Composable
internal fun WidgetBackgroundChoice(selected: WidgetBackground, onSelect: (WidgetBackground) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Hintergrund")
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            WidgetBackground.entries.forEach { option ->
                val isSelected = option == selected
                Column(
                    Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                        .selectable(isSelected, role = Role.RadioButton, onClick = { onSelect(option) }).padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Preview(option, isSelected)
                    Text(option.label(), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
        }
    }
}

/** A tiny widget on a sample wallpaper (dark for light text, light for dark text). */
@Composable
private fun Preview(option: WidgetBackground, selected: Boolean) {
    val wallpaper = when (option) {
        WidgetBackground.TransparentLight -> Color(0xFF37474F)
        WidgetBackground.TransparentDark -> Color(0xFFCFD8DC)
        WidgetBackground.Opaque -> Color(0xFF78909C)
    }
    val ink = when (option) {
        WidgetBackground.TransparentLight -> Color.White
        else -> NoteColors.text
    }
    val border = if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium).background(wallpaper)
            .border(border, MaterialTheme.shapes.medium).padding(10.dp),
    ) {
        val paper = if (option == WidgetBackground.Opaque) Modifier.background(NoteColors.background(NoteColorNames.DEFAULT), MaterialTheme.shapes.small) else Modifier
        Column(Modifier.fillMaxSize().then(paper).padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (option != WidgetBackground.Opaque) Box(Modifier.width(3.dp).height(12.dp).background(NoteColors.accent(NoteColorNames.DEFAULT)))
            Box(Modifier.fillMaxWidth(.8f).height(5.dp).background(ink, MaterialTheme.shapes.extraSmall))
            Box(Modifier.fillMaxWidth(.6f).height(5.dp).background(ink.copy(alpha = .7f), MaterialTheme.shapes.extraSmall))
            Box(Modifier.fillMaxWidth(.7f).height(5.dp).background(ink.copy(alpha = .7f), MaterialTheme.shapes.extraSmall))
        }
        if (selected) Icon(Icons.Filled.CheckCircle, "gewählt", tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.align(Alignment.TopEnd).size(20.dp).background(MaterialTheme.colorScheme.surface, CircleShape))
    }
}
