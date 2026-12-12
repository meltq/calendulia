package de.jeanlucmakiola.calendula.widget.focus

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import de.jeanlucmakiola.calendula.data.prefs.PastEventDisplay
import de.jeanlucmakiola.calendula.domain.EventInstance
import de.jeanlucmakiola.calendula.ui.agenda.AgendaDay
import de.jeanlucmakiola.calendula.ui.agenda.AgendaRange
import de.jeanlucmakiola.calendula.widget.AgendaWidgetOptions
import de.jeanlucmakiola.calendula.widget.DaysWidgetData
import de.jeanlucmakiola.calendula.widget.WidgetAppearance
import de.jeanlucmakiola.calendula.widget.WidgetSize
import de.jeanlucmakiola.floret.glance.WidgetBackground
import de.jeanlucmakiola.floret.prefs.ThemeMode
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

@OptIn(ExperimentalGlanceApi::class, ExperimentalGlanceRemoteViewsApi::class)
@RunWith(AndroidJUnit4::class)
class FocusWidgetRenderTest {
    @Test fun rendersThreeActivitiesOnTransparentBackground() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val now = Instant.parse("2030-01-07T10:00:00Z")
        fun event(id: Long, title: String, start: Instant, end: Instant) = EventInstance(
            id, id, 1, title, start, end, false, 0xff559972.toInt(), null,
        )
        val first = event(1, "Current", now - 1.hours, now + 1.hours)
        val next = event(2, "Next", now + 2.hours, now + 3.hours)
        val later = event(3, "Later", now + 26.hours, now + 27.hours)
        val data = DaysWidgetData.Ready(
            today = LocalDate(2030, 1, 7), firstDay = LocalDate(2030, 1, 7), lastDay = LocalDate(2030, 1, 8),
            days = listOf(AgendaDay(LocalDate(2030, 1, 7), listOf(first, next)), AgendaDay(LocalDate(2030, 1, 8), listOf(later))),
            weekStart = DayOfWeek.MONDAY, is24Hour = true, soften = false,
            options = AgendaWidgetOptions(AgendaRange.Week, WidgetSize.SMALL, true, PastEventDisplay.SHOW), now = now,
        )
        val remote = GlanceRemoteViews().compose(context, DpSize(250.dp, 180.dp)) {
            FocusWidgetContent(data, WidgetAppearance(background = WidgetBackground.TRANSPARENT), ThemeMode.SYSTEM)
        }.remoteViews
        val texts = mutableListOf<String>()
        var cornerAlpha = -1
        instrumentation.runOnMainSync {
            val root = remote.apply(context, FrameLayout(context))
            fun visit(v: View) {
                if (v is TextView) texts += v.text.toString()
                if (v is ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
            }
            visit(root)
            val width = (250 * context.resources.displayMetrics.density).toInt()
            val height = (180 * context.resources.displayMetrics.density).toInt()
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, width, height)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            cornerAlpha = Color.alpha(bitmap.getPixel(0, 0))
        }
        assertThat(texts).containsAtLeast("Current", "Next", "Later")
        assertThat(cornerAlpha).isEqualTo(0)
    }
}
