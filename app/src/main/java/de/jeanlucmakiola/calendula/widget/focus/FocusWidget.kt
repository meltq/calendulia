package de.jeanlucmakiola.calendula.widget.focus

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.state.PreferencesGlanceStateDefinition
import de.jeanlucmakiola.calendula.R
import de.jeanlucmakiola.calendula.domain.EventInstance
import de.jeanlucmakiola.calendula.ui.common.CalendarView
import de.jeanlucmakiola.calendula.widget.*
import de.jeanlucmakiola.floret.components.Position
import de.jeanlucmakiola.floret.glance.WidgetData
import de.jeanlucmakiola.floret.glance.WidgetMessage
import de.jeanlucmakiola.floret.glance.currentRefreshStamp
import de.jeanlucmakiola.floret.glance.refreshStamp
import de.jeanlucmakiola.floret.prefs.ThemeMode
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** Current and upcoming timed activities, on a transparent background by default. */
class FocusWidget : GlanceAppWidget() {
    override val stateDefinition = PreferencesGlanceStateDefinition
    override val sizeMode = SizeMode.Exact
    override val previewSizeMode = previewSizeOf(WidgetKind.FOCUS)
    override suspend fun providePreview(context: Context, widgetCategory: Int) = provideSamplePreview(context, WidgetKind.FOCUS)

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val widgetData = WidgetData(context.loadPlacedFocus(id), refreshStamp(context, id))
        provideContent {
            val loaded = widgetData.current(currentRefreshStamp()) { context.loadPlacedFocus(id) }
            InAppLanguage {
                FocusWidgetContent(loaded.content, currentState<Preferences>().widgetAppearance(WidgetKind.FOCUS), loaded.appTheme)
            }
        }
    }
}

class FocusWidgetReceiver : CalendulaWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FocusWidget()
}

/** Return running events first, then upcoming events; never repeat a multi-day occurrence. */
internal fun focusEvents(data: DaysWidgetData.Ready): List<EventInstance> = data.days
    .flatMap { it.events }
    .asSequence()
    .filter { !it.isAllDay && it.end > data.now }
    .distinctBy { it.instanceId to it.start }
    .sortedWith(compareBy<EventInstance>({ if (it.start <= data.now) 0 else 1 }, { it.start }, { it.end }, { it.eventId }))
    .toList()

/** Widen the search only when the nearby calendar doesn't have three activities. */
internal suspend fun Context.loadFocus(load: WidgetLoadContext): Themed<DaysWidgetData> {
    var loaded = loadDays(load) { today, _ -> today..today.plus(6, DateTimeUnit.DAY) }
    for (days in listOf(30, 90, 365)) {
        val ready = loaded.content as? DaysWidgetData.Ready ?: return loaded
        if (focusEvents(ready).size >= 3) break
        loaded = loadDays(load) { today, _ -> today..today.plus(days - 1, DateTimeUnit.DAY) }
    }
    return loaded
}

/** Refresh at the next start or end, including during a gap or an overlap. */
internal fun nextFocusBoundary(events: List<EventInstance>, now: Instant): Instant? = events
    .asSequence().flatMap { sequenceOf(it.start, it.end) }.filter { it > now }.minOrNull()

internal fun focusDayBreak(previous: EventInstance, next: EventInstance, zone: TimeZone): Boolean =
    previous.start.toLocalDateTime(zone).date != next.start.toLocalDateTime(zone).date

private suspend fun Context.loadPlacedFocus(id: GlanceId): Themed<DaysWidgetData> {
    val loaded = loadFocus(widgetLoadContext(id))
    val widgetId = GlanceAppWidgetManager(this).getAppWidgetId(id)
    val data = loaded.content as? DaysWidgetData.Ready
    val next = data?.let { nextFocusBoundary(focusEvents(it), it.now) }
    if (next == null) WidgetTicks.cancel(this, WidgetKind.FOCUS, widgetId)
    else WidgetTicks.schedule(this, WidgetKind.FOCUS, widgetId, next)
    return loaded
}

@Composable
internal fun FocusWidgetContent(data: DaysWidgetData, appearance: WidgetAppearance, appTheme: ThemeMode) {
    CalendulaWidgetRoot(appearance, appTheme) {
        val context = LocalContext.current
        when (data) {
            DaysWidgetData.NeedsPermission -> WidgetMessage(context.getString(R.string.widget_needs_permission))
            is DaysWidgetData.Ready -> {
                val events = focusEvents(data).take(3)
                val metrics = compactRowMetrics(data.options.textSize, context.resources.configuration.fontScale)
                if (events.isEmpty()) {
                    WidgetMessage(context.getString(R.string.widget_upcoming_empty))
                } else {
                    Column(modifier = GlanceModifier.fillMaxSize().padding(4.dp)) {
                        events.forEachIndexed { index, event ->
                            if (index > 0) {
                                if (focusDayBreak(events[index - 1], event, systemZone())) {
                                    Box(GlanceModifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp).height(1.dp).background(GlanceTheme.colors.outline)) {}
                                } else {
                                    Spacer(GlanceModifier.height(4.dp))
                                }
                            }
                            WidgetEventRow(
                                event = event,
                                secondary = "${formatWidgetTime(event.start, data.is24Hour)} – ${formatWidgetTime(event.end, data.is24Hour)}",
                                soften = data.soften,
                                metrics = metrics,
                                position = Position.Alone,
                                source = CalendarView.Agenda,
                            )
                        }
                    }
                }
            }
        }
    }
}
