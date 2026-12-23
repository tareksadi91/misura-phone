package com.misura.phone.screen

import com.misura.core.widget.plays
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import com.misura.core.widget.HabitSpec
import com.misura.core.widget.Size
import com.misura.core.widget.accountingDay
import com.misura.core.widget.app
import com.misura.core.widget.line
import com.misura.core.widget.week
import com.misura.phone.cards.Kind
import com.misura.phone.cards.LocalRadii
import com.misura.phone.cards.M
import com.misura.phone.cards.MButton
import com.misura.phone.cards.ST
import com.misura.phone.cards.T
import com.misura.phone.cards.u
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.WeekFields

/** What each size is, under the dots (the approved mockup's words). */
internal fun sizeNote(s: Size, plays: Boolean) = when (s) {
    Size.SMALL -> "a line, like a shortcut"
    Size.MEDIUM -> "cover, title and " + if (plays) "Play" else "Open" // the tile's own button word (Codex P3, 23 Dec)
    Size.LARGE -> "plus this week"
}

/** The previews' scale: the real tiles, a little smaller, so the neighbours peek in at the sides (mockup: 88 %). */
private const val PREVIEW_SCALE = .88f

/**
 * The pick card (Phase 2, design-system §13 "Pick card"): "Pick a size", then the three sizes as the real Home composables (the same
 * [HabitTile] and [HabitLine]) at 88 % straight on the screen, no card around them, swiped sideways with the neighbours peeking; dots and
 * the size's name; Add to Home (keeps exactly this description at the size in front) and Change (the owner types the change). The
 * previews use the app's kept cover when there is one, else the plain look; nothing in them taps.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun WidgetPickCard(spec: HabitSpec, cover: (String) -> android.graphics.Bitmap?, onAdd: (Size) -> Unit, onChange: () -> Unit) {
    val pkg = spec.app
    val appName = pkg?.let { rememberAppName(it) }
    val mark = pkg?.let { rememberAppMark(it) }
    val coverImage by produceState<ImageBitmap?>(null, pkg) {
        value = pkg?.let { p -> withContext(Dispatchers.IO) { runCatching { cover(p)?.asImageBitmap() }.getOrNull() } }
    }
    val zone = ZoneId.systemDefault()
    val locale = java.util.Locale.getDefault()
    val firstDay = WeekFields.of(locale).firstDayOfWeek
    val today = accountingDay(System.currentTimeMillis(), zone)
    val wk = week(emptySet(), today, firstDay, since = today) // a new widget: no earlier day counts
    val labels = (0L until 7L).map { firstDay.plus(it).getDisplayName(TextStyle.NARROW, locale) }
    val pager = rememberPagerState(initialPage = spec.size.ordinal) { Size.entries.size }
    val size = Size.entries[pager.currentPage]
    // Bounded by Home's bottom slot (the input row keeps its room). The buttons always stay whole: when the keyboard leaves less than the card
    // needs, the part above them (heading, previews, dots) gives way and scrolls (phone round, 18 Dec).
    Column(Modifier.fillMaxWidth().testTag("widget-pick"), verticalArrangement = Arrangement.spacedBy(M.p)) {
      Column(Modifier.weight(1f, fill = false).verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(M.p)) {
        Text("Pick a size", style = T.who, modifier = Modifier.padding(horizontal = M.gutter - M.m).padding(bottom = 8.u).semantics { heading() })
        // One height for all three sizes: the Large tile, laid out but never drawn, sets the room; the pager fills it and centres each
        // preview in it, so nothing below or above moves while the owner swipes.
        Box(Modifier.fillMaxWidth()) {
        fun face(s: Size) = HabitFace(spec.title, appName, spec.line(s, null, wk), false, wk, labels, coverImage, mark, spec.plays)
        Box(Modifier.fillMaxWidth().padding(horizontal = 28.u).graphicsLayer { alpha = 0f }.clearAndSetSemantics { }) {
            HabitTile(face(Size.LARGE), true, {}, {}, emptyList())
        }
        HorizontalPager(pager, Modifier.matchParentSize(), contentPadding = PaddingValues(horizontal = 28.u), verticalAlignment = Alignment.CenterVertically) { page ->
            val s = Size.entries[page]
            val face = face(s)
            // Seen, not used: the previews are pictures of the tile (no taps, one description for TalkBack).
            Box(Modifier.testTag("pick-" + s.name.lowercase()).fillMaxWidth().graphicsLayer { scaleX = PREVIEW_SCALE; scaleY = PREVIEW_SCALE }
                .clearAndSetSemantics { contentDescription = "${spec.title}, ${s.name.lowercase()} widget" }) {
                if (s == Size.SMALL) Box(Modifier.fillMaxWidth().background(M.surface, RoundedCornerShape(LocalRadii.current.card)).padding(horizontal = 12.u)) {
                    HabitLine(face, {}, {}, emptyList())
                } else HabitTile(face, s == Size.LARGE, {}, {}, emptyList())
            }
        }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            Size.entries.forEach { s -> Box(Modifier.padding(horizontal = 3.5.u).size(7.u).background(if (s == size) M.text else M.barOff, CircleShape)) }
        }
        Text(buildAnnotatedString {
            withStyle(SpanStyle(color = M.text, fontWeight = FontWeight.SemiBold)) { append(size.name.lowercase().replaceFirstChar { it.uppercase() }) }
            append(" · " + sizeNote(size, spec.plays))
        }, style = ST.step.copy(color = M.text2), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().testTag("pick-size"))
        // A reviewed action says what Play does (it starts playing, not just the app), in the action table's words (Astra, 23 Dec).
        (spec.target as? com.misura.core.shortcut.Target.Link)?.let { com.misura.core.shortcut.appActionFor(it.template) }?.let { a ->
            Text(a.does, style = ST.step.copy(color = M.text2), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().testTag("pick-action"))
        }
      }
        Row(Modifier.padding(top = 8.u), horizontalArrangement = Arrangement.spacedBy(M.p)) {
            MButton("Add to Home", Kind.Commit, Modifier.weight(1f)) { onAdd(size) }
            MButton("Change", Kind.Secondary) { onChange() }
        }
    }
}
